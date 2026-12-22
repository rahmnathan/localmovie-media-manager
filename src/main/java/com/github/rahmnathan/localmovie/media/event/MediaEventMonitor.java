package com.github.rahmnathan.localmovie.media.event;

import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.media.MediaDisk;
import com.github.rahmnathan.localmovie.media.event.files.DirectoryMonitorObserver;
import com.github.rahmnathan.localmovie.data.MediaJobStatus;
import com.github.rahmnathan.localmovie.media.exception.InvalidMediaException;
import com.github.rahmnathan.localmovie.persistence.entity.MediaJob;
import com.github.rahmnathan.localmovie.persistence.repository.MediaJobRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.integration.support.locks.LockRegistry;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.Lock;

import static com.github.rahmnathan.localmovie.web.filter.LoggingFilter.X_CORRELATION_ID;

@Slf4j
@Service
@RequiredArgsConstructor
public class MediaEventMonitor implements DirectoryMonitorObserver {

    public static final Set<String> ACTIVE_STATUSES = Set.of(MediaJobStatus.QUEUED.name(), MediaJobStatus.RUNNING.name());
    private static final Set<String> PRODUCED_OUTPUT_STATUSES = Set.of(MediaJobStatus.SUCCEEDED.name());

    private final MediaJobRepository mediaJobRepository;
    private final MediaEventService eventService;
    private final ServiceConfig serviceConfig;
    private final LockRegistry lockRegistry;
    @Setter(AccessLevel.PACKAGE)
    private Duration writeCheckInterval = Duration.ofSeconds(10);

    @Override
    public void directoryModified(WatchEvent.Kind event, File file) throws InvalidMediaException, IOException {
        MDC.put(X_CORRELATION_ID, UUID.randomUUID().toString());

        String absolutePath = file.getAbsolutePath();

        // Only process events on one instance
        Lock directoryModificationLock = lockRegistry.obtain(event.name() + ":" + absolutePath);
        boolean lockAcquired = directoryModificationLock.tryLock();
        if (!lockAcquired) {
            log.info("Lock ({}) is currently held by another instance.", directoryModificationLock);
            MDC.clear();
            return;
        }

        try {
            if (absolutePath.endsWith("partial~") || MediaJobArtifacts.isSubtitleSyncArtifact(file) || isActiveConversion(file)) {
                log.info("File {} is currently managed by a background media job. Skipping event.", absolutePath);
                return;
            }

            MediaPath path = MediaPath.parse(file);

            if (event == StandardWatchEventKinds.ENTRY_CREATE && !path.isIgnore()) {
                if (isProducedConversionOutput(file)) {
                    log.info("File {} was produced by a completed conversion job. Skipping create event.", absolutePath);
                    return;
                }

                if (!waitForWriteComplete(file)) {
                    log.info("File {} is gone again. Skipping create event.", absolutePath);
                    return;
                }

                if (eventService.isUnchanged(path)) {
                    log.info("File {} is already in the library. Skipping create event.", absolutePath);
                    return;
                }

                if (eventService.relocateIfMoved(path)) {
                    return;
                }

                if (path.isStreamable() && serviceConfig.getConversionService().isEnabled()) {
                    // An existing copy stays available until the conversion has succeeded and replaces it.
                    queueConversionJob(path);
                } else {
                    eventService.handleCreateEvent(path);
                }
            } else if (event == StandardWatchEventKinds.ENTRY_DELETE) {
                if (!MediaDisk.isReachable(file)) {
                    log.warn("Disk is offline, not removing {} from the library.", absolutePath);
                    return;
                }

                clearProducedConversionOutput(file);
                if (file.exists()) {
                    log.info("File {} is back again. Skipping delete event.", absolutePath);
                    return;
                }
                eventService.handleDeleteEvent(path);
            }
        } finally {
            directoryModificationLock.unlock();
            MDC.clear();
        }
    }

    private void queueConversionJob(MediaPath path) {
        String jobId = path.asJobId();
        log.info("Queuing video conversion jobId: {}", jobId);

        MediaJob mediaJob = MediaJob.builder()
                .inputFile(path.getAbsolutePath())
                .outputFile(path.getDestinationPath())
                .jobId(jobId)
                .status(MediaJobStatus.QUEUED.name())
                .build();

        mediaJobRepository.save(mediaJob);
    }

    private boolean isActiveConversion(File file) {
        String filePath = file.toString();
        return mediaJobRepository.existsByOutputFileAndStatusIn(filePath, ACTIVE_STATUSES) ||
                mediaJobRepository.existsByInputFileAndStatusIn(filePath, ACTIVE_STATUSES);
    }

    private boolean isProducedConversionOutput(File file) {
        return mediaJobRepository.existsByOutputFileAndStatusIn(file.toString(), PRODUCED_OUTPUT_STATUSES);
    }

    private void clearProducedConversionOutput(File file) {
        var completedOutputJobs = mediaJobRepository.findAllByOutputFile(file.toString()).stream()
                .filter(job -> MediaJobStatus.SUCCEEDED.name().equals(job.getStatus()))
                .toList();
        if (!completedOutputJobs.isEmpty()) {
            log.info("Clearing completed conversion output history for deleted file: {}", file);
            mediaJobRepository.deleteAll(completedOutputJobs);
        }
    }

    /**
     * Waits until the file stops changing. The interval has to be longer than the time NFS clients cache file
     * attributes (3 seconds and up), or a file that is still being copied looks finished.
     *
     * @return false if the file no longer exists
     */
    private boolean waitForWriteComplete(File file) {
        while (file.exists()) {
            long size = file.length();
            long lastModified = file.lastModified();

            try {
                Thread.sleep(writeCheckInterval);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for file write to complete: " + file, e);
            }

            if (file.exists() && size == file.length() && lastModified == file.lastModified()) {
                return true;
            }
        }
        return false;
    }
}
