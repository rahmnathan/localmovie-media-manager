package com.github.rahmnathan.localmovie.media.job;

import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.media.event.MediaEventService;
import com.github.rahmnathan.localmovie.data.MediaJobStatus;
import com.github.rahmnathan.localmovie.media.exception.InvalidMediaException;
import com.github.rahmnathan.localmovie.persistence.entity.MediaJob;
import com.github.rahmnathan.localmovie.persistence.repository.MediaJobRepository;
import com.github.rahmnathan.localmovie.media.MediaDisk;
import com.github.rahmnathan.localmovie.media.omdb.MediaProvider;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tag;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.MDC;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.rahmnathan.localmovie.web.filter.LoggingFilter.X_CORRELATION_ID;

@Slf4j
@Service
public class MediaJobService {
    private final AtomicInteger queuedConversionGauge = Metrics.gauge("localmovie.conversions.queued", new AtomicInteger(0));
    private final AtomicInteger activeConversionGauge = Metrics.gauge("localmovie.conversions.active", new AtomicInteger(0));

    private static final String JOB_ID_METRIC_TAG = "jobId";
    private static final int MAX_FAILED_UPDATES = 120; // one hour
    private static final int MISSING_JOB_GRACE_MINUTES = 10;
    private static final long MAX_SUBTITLE_BYTES = 5 * 1024 * 1024;

    private final MediaJobRepository mediaJobRepository;
    private final KubernetesService kubernetesService;
    private final MediaEventService mediaEventService;
    private final MeterRegistry meterRegistry;
    private final ServiceConfig serviceConfig;
    private final FfmpegVideoConverter videoConverter;
    private final MediaProvider mediaProvider;
    private final Map<Long, Integer> failedUpdates = new ConcurrentHashMap<>();

    public MediaJobService(MediaJobRepository mediaJobRepository,
                           KubernetesService kubernetesService,
                           MediaEventService mediaEventService,
                           MeterRegistry meterRegistry,
                           ServiceConfig serviceConfig,
                           FfmpegVideoConverter videoConverter,
                           MediaProvider mediaProvider) {
        this.mediaJobRepository = mediaJobRepository;
        this.kubernetesService = kubernetesService;
        this.mediaEventService = mediaEventService;
        this.meterRegistry = meterRegistry;
        this.serviceConfig = serviceConfig;
        this.videoConverter = videoConverter;
        this.mediaProvider = mediaProvider;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void init() {
        log.info("Number of concurrent video conversions allowed: {}", serviceConfig.getDirectoryMonitor().getConcurrentConversionLimit());
    }

    @Scheduled(fixedDelay = 30000L)
    @SchedulerLock(name = "scan-queued-jobs-lock")
    public void scanQueuedJobs() {
        long startTime = System.currentTimeMillis();
        MDC.put(X_CORRELATION_ID, UUID.randomUUID().toString());

        int runningCount = mediaJobRepository.countAllByStatus(MediaJobStatus.RUNNING.name());
        int queuedCount = mediaJobRepository.countAllByStatus(MediaJobStatus.QUEUED.name());

        if (runningCount > 0 || queuedCount > 0) {
            log.info("Found {} active conversions and {} queued conversions.", runningCount, queuedCount);
        }

        // Launch new conversions, if applicable
        if (runningCount < serviceConfig.getDirectoryMonitor().getConcurrentConversionLimit() && queuedCount > 0) {

            int jobsToLaunch = Math.min(serviceConfig.getDirectoryMonitor().getConcurrentConversionLimit() - runningCount, queuedCount);
            List<MediaJob> mediaJobList = mediaJobRepository.findAllByStatusOrderByCreatedAsc(MediaJobStatus.QUEUED.name()).stream()
                    .limit(jobsToLaunch)
                    .toList();

            log.info("Launching {} new conversions.", mediaJobList.size());
            // Each job is saved on its own, so a job that can't start doesn't hold up the others.
            mediaJobList.forEach(this::launch);
        }

        MDC.clear();
        meterRegistry.timer("localmovies.scan-queued-jobs").record(System.currentTimeMillis() - startTime, TimeUnit.MILLISECONDS);
    }

    @Scheduled(fixedDelay = 30000L)
    @SchedulerLock(name = "update-job-status-lock")
    public void updateJobStatus() {
        long startTime = System.currentTimeMillis();
        MDC.put(X_CORRELATION_ID, UUID.randomUUID().toString());

        log.debug("Updating job status.");

        List<MediaJob> mediaJobs = mediaJobRepository.findAllByStatusOrderByCreatedAsc(MediaJobStatus.RUNNING.name());

        for (MediaJob mediaJob : mediaJobs) {
            try {
                updateJob(mediaJob);
                failedUpdates.remove(mediaJob.getId());
            } catch (KubernetesClientException e) {
                // The conversion itself isn't affected by an unreachable API, so this never counts as a failure.
                log.warn("Kubernetes is unavailable, can't update conversion jobId: {}", mediaJob.getJobId(), e);
            } catch (IOException | RuntimeException e) {
                // Every step can be repeated, so try again on the next run. Give up eventually to free the slot.
                int failures = failedUpdates.merge(mediaJob.getId(), 1, Integer::sum);
                log.error("Failed to update conversion jobId: {} (attempt {} of {})", mediaJob.getJobId(), failures, MAX_FAILED_UPDATES, e);
                if (failures >= MAX_FAILED_UPDATES) {
                    failedUpdates.remove(mediaJob.getId());
                    setStatus(mediaJob, MediaJobStatus.FAILED);
                }
            }
        }

        int runningCount = mediaJobRepository.countAllByStatus(MediaJobStatus.RUNNING.name());
        activeConversionGauge.set(runningCount);
        int queuedCount = mediaJobRepository.countAllByStatus(MediaJobStatus.QUEUED.name());
        queuedConversionGauge.set(queuedCount);

        MDC.clear();
        meterRegistry.timer("localmovies.update-job-status").record(System.currentTimeMillis() - startTime, TimeUnit.MILLISECONDS);
    }

    @Scheduled(fixedDelay = 30000L)
    @SchedulerLock(name = "record-etas-lock")
    public void extractAndRecordETAs() throws IOException {
        long startTime = System.currentTimeMillis();
        MDC.put(X_CORRELATION_ID, UUID.randomUUID().toString());

        List<MediaJob> mediaJobs = mediaJobRepository.findAllByStatusOrderByCreatedAsc(MediaJobStatus.RUNNING.name());
        for (MediaJob mediaJob : mediaJobs) {
            kubernetesService.getETA(mediaJob.getJobId()).ifPresent(value -> meterRegistry.timer("conversion.time.left", List.of(Tag.of(JOB_ID_METRIC_TAG, mediaJob.getJobId()))).record(value));
        }

        MDC.clear();
        meterRegistry.timer("localmovies.record-etas").record(System.currentTimeMillis() - startTime, TimeUnit.MILLISECONDS);
    }

    private void launch(MediaJob mediaJob) {
        String jobId = mediaJob.getJobId();
        try {
            File inputFile = new File(mediaJob.getInputFile());
            if (!MediaDisk.isReachable(inputFile)) {
                log.warn("Disk is offline, conversion stays queued. jobId: {}", jobId);
                return;
            }
            if (!inputFile.exists()) {
                log.warn("Input file no longer exists, not converting: {}", inputFile);
                setStatus(mediaJob, MediaJobStatus.FAILED);
                return;
            }

            Optional<MediaJobStatus> existing = kubernetesService.getJobStatus(jobId);
            if (existing.isPresent() && existing.get() == MediaJobStatus.RUNNING) {
                log.info("Conversion is already running for jobId: {}", jobId);
                setStatus(mediaJob, MediaJobStatus.RUNNING);
                return;
            } else if (existing.isPresent()) {
                log.info("Removing finished job from an earlier conversion, launching on the next run. jobId: {}", jobId);
                kubernetesService.deleteJob(jobId);
                return;
            }

            log.info("Launching video conversion for jobId: {}", jobId);
            File stagingOutputFile = getStagingOutputFile(mediaJob);
            Files.deleteIfExists(stagingOutputFile.toPath());
            Files.deleteIfExists(getSubtitleFile(mediaJob));
            videoConverter.launchVideoConverter(jobId, inputFile, stagingOutputFile, preferredAudioLanguages(mediaJob));
            setStatus(mediaJob, MediaJobStatus.RUNNING);
        } catch (KubernetesClientException e) {
            if (isRejected(e)) {
                log.error("Kubernetes refused the conversion for jobId: {}", jobId, e);
                setStatus(mediaJob, MediaJobStatus.FAILED);
            } else {
                log.warn("Kubernetes is unavailable, conversion stays queued. jobId: {}", jobId, e);
            }
        } catch (IOException | RuntimeException e) {
            log.error("Failed to launch video conversion for jobId: {}", jobId, e);
            setStatus(mediaJob, MediaJobStatus.FAILED);
        }
    }

    /** True when sending the same job again can't help (e.g. invalid or forbidden), unlike an outage. */
    private static boolean isRejected(KubernetesClientException e) {
        return e.getCode() >= 400 && e.getCode() < 500 && e.getCode() != 409 && e.getCode() != 429;
    }

    private List<String> preferredAudioLanguages(MediaJob mediaJob) {
        String originalLanguage = null;
        try {
            MediaPath path = MediaPath.parse(mediaJob.getInputFile());
            // OMDb looks episodes up through their series
            MediaPath titlePath = path.getSeriesPath() != null ? path.getSeriesPath() : path;
            originalLanguage = mediaProvider.getOriginalLanguage(titlePath.getTitle(), titlePath.getReleaseYear(), titlePath.getMediaType())
                    .orElse(null);
        } catch (InvalidMediaException e) {
            log.warn("Can't look up the original language of {}", mediaJob.getInputFile());
        }
        return AudioLanguages.preferred(originalLanguage);
    }

    private void updateJob(MediaJob mediaJob) throws IOException {
        if (!MediaDisk.isReachable(new File(mediaJob.getInputFile()))) {
            log.warn("Disk is offline, can't update conversion jobId: {}", mediaJob.getJobId());
            return;
        }

        Optional<MediaJobStatus> jobStatus = kubernetesService.getJobStatus(mediaJob.getJobId());
        if (jobStatus.isEmpty()) {
            handleMissingJob(mediaJob);
        } else if (jobStatus.get() == MediaJobStatus.SUCCEEDED) {
            log.info("Found completed job for input file: {}", mediaJob.getInputFile());
            if (publishOutput(mediaJob)) {
                setStatus(mediaJob, MediaJobStatus.SUCCEEDED);
            } else {
                log.error("Conversion succeeded but there is no output, keeping the original: {}", mediaJob.getInputFile());
                setStatus(mediaJob, MediaJobStatus.FAILED);
            }
            deleteKubernetesJob(mediaJob);
        } else if (jobStatus.get() == MediaJobStatus.FAILED) {
            log.warn("Found failed job, keeping the original: {}", mediaJob.getInputFile());
            Files.deleteIfExists(getStagingOutputFile(mediaJob).toPath());
            Files.deleteIfExists(getSubtitleFile(mediaJob));
            setStatus(mediaJob, MediaJobStatus.FAILED);
            deleteKubernetesJob(mediaJob);
        }
    }

    /**
     * Swaps the checked output in, removes the original and updates the library. Safe to repeat after stopping at
     * any point: the Kubernetes job is only deleted once all of it is done.
     *
     * @return false when there is no output, in which case nothing was changed
     */
    private boolean publishOutput(MediaJob mediaJob) throws IOException {
        Path stagingOutput = getStagingOutputFile(mediaJob).toPath();
        Path output = Path.of(mediaJob.getOutputFile());
        Path input = Path.of(mediaJob.getInputFile());

        if (Files.exists(stagingOutput)) {
            Files.move(stagingOutput, output, StandardCopyOption.REPLACE_EXISTING);
        } else if (!isOutputOfThisJob(output, mediaJob)) {
            return false;
        }

        if (!input.equals(output)) {
            Files.deleteIfExists(input);
        }

        try {
            mediaEventService.handleConvertedFile(MediaPath.parse(input.toString()), MediaPath.parse(output.toString()));
        } catch (InvalidMediaException e) {
            log.info("Failed to handle create event for output file: {}", output);
        }
        storeSubtitle(mediaJob);
        return true;
    }

    /** Best effort: when this fails, the subtitle comes from OpenSubtitles like for files that have none. */
    private void storeSubtitle(MediaJob mediaJob) {
        Path subtitle = getSubtitleFile(mediaJob);
        try {
            if (!Files.exists(subtitle)) {
                return;
            }
            if (Files.size(subtitle) <= MAX_SUBTITLE_BYTES) {
                mediaEventService.handleEmbeddedSubtitle(MediaPath.parse(mediaJob.getOutputFile()), Files.readString(subtitle));
            } else {
                log.warn("Ignoring oversized subtitle file: {}", subtitle);
            }
            Files.delete(subtitle);
        } catch (IOException | InvalidMediaException | RuntimeException e) {
            log.warn("Failed to store the subtitle of {}", mediaJob.getOutputFile(), e);
        }
    }

    /** An output newer than the job was moved into place by an earlier run; an older one is a previous copy. */
    private static boolean isOutputOfThisJob(Path output, MediaJob mediaJob) throws IOException {
        return Files.exists(output) && Files.getLastModifiedTime(output).toInstant()
                .isAfter(mediaJob.getCreated().atZone(ZoneId.systemDefault()).toInstant());
    }

    private void handleMissingJob(MediaJob mediaJob) throws IOException {
        if (mediaJob.getUpdated().isAfter(LocalDateTime.now().minusMinutes(MISSING_JOB_GRACE_MINUTES))) {
            log.warn("Could not find status for kubernetes job with jobId: {}", mediaJob.getJobId());
        } else if (Files.exists(Path.of(mediaJob.getInputFile()))) {
            log.warn("Kubernetes job is gone, converting again. jobId: {}", mediaJob.getJobId());
            setStatus(mediaJob, MediaJobStatus.QUEUED);
        } else if (getStagingOutputFile(mediaJob).exists()) {
            // Without its job there is no telling whether this output is complete, so it must not replace anything.
            log.error("Original and kubernetes job are gone, leaving unchecked output in {}", getStagingOutputFile(mediaJob));
            setStatus(mediaJob, MediaJobStatus.FAILED);
        } else {
            setStatus(mediaJob, publishOutput(mediaJob) ? MediaJobStatus.SUCCEEDED : MediaJobStatus.FAILED);
        }
    }

    private void deleteKubernetesJob(MediaJob mediaJob) {
        try {
            kubernetesService.deleteJob(mediaJob.getJobId());
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to delete kubernetes job, it expires by itself. jobId: {}", mediaJob.getJobId(), e);
        }
    }

    private void setStatus(MediaJob mediaJob, MediaJobStatus status) {
        mediaJob.setStatus(status.name());
        mediaJobRepository.save(mediaJob);
    }

    /** Written by convert.sh when the original has English subtitles. */
    private Path getSubtitleFile(MediaJob mediaJob) {
        return Path.of(mediaJob.getOutputFile() + ".vtt.partial~");
    }

    private File getStagingOutputFile(MediaJob mediaJob) {
        return new File(mediaJob.getOutputFile() + ".partial~");
    }
}
