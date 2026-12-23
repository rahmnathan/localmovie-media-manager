package com.github.rahmnathan.localmovie.media.job;

import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.data.MediaJobStatus;
import com.github.rahmnathan.localmovie.media.event.MediaEventService;
import com.github.rahmnathan.localmovie.media.omdb.MediaProvider;
import com.github.rahmnathan.localmovie.persistence.entity.MediaJob;
import com.github.rahmnathan.localmovie.persistence.repository.MediaJobRepository;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Failure handling of conversions. Needs no database, unlike {@link MediaJobServiceTest}. */
class MediaJobServiceUnitTest {
    private final MediaJobRepository jobRepository = mock(MediaJobRepository.class);
    private final MediaEventService eventService = mock(MediaEventService.class);
    private final KubernetesService kubernetesService = mock(KubernetesService.class);
    private final FfmpegVideoConverter converter = mock(FfmpegVideoConverter.class);
    private final MediaProvider mediaProvider = mock(MediaProvider.class);
    private MediaJobService service;

    @TempDir
    Path tempDir;
    private Path movies;
    private long nextId = 1;

    @BeforeEach
    void setUp() throws Exception {
        movies = Files.createDirectories(tempDir.resolve("LocalMedia").resolve("Movies"));
        ServiceConfig config = new ServiceConfig();
        ServiceConfig.ConversionServiceConfig conversion = new ServiceConfig.ConversionServiceConfig();
        conversion.setEnabled(true);
        config.setConversionService(conversion);
        ServiceConfig.MediaEventMonitorConfig monitor = new ServiceConfig.MediaEventMonitorConfig();
        monitor.setConcurrentConversionLimit(3);
        config.setDirectoryMonitor(monitor);
        when(mediaProvider.getOriginalLanguage(any(), any(), any())).thenReturn(Optional.empty());
        service = newService(config);
    }

    @Test
    void rejectedJobDoesNotBlockTheQueue() throws Exception {
        MediaJob rejected = job("Rejected", MediaJobStatus.QUEUED);
        MediaJob next = job("Next", MediaJobStatus.QUEUED);
        queued(rejected, next);
        doThrow(new KubernetesClientException("label too long", 422, null))
                .when(converter).launchVideoConverter(eq(rejected.getJobId()), any(), any(), anyList());

        service.scanQueuedJobs();

        assertEquals("FAILED", rejected.getStatus());
        assertEquals("RUNNING", next.getStatus());
    }

    @Test
    void jobStaysQueuedWhileKubernetesIsUnavailable() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.QUEUED);
        queued(job);
        doThrow(new KubernetesClientException("connection refused"))
                .when(converter).launchVideoConverter(any(), any(), any(), anyList());

        service.scanQueuedJobs();

        assertEquals("QUEUED", job.getStatus());
    }

    @Test
    void picksOriginalLanguage() throws Exception {
        queued(job("Movie", MediaJobStatus.QUEUED));
        when(mediaProvider.getOriginalLanguage(any(), any(), any())).thenReturn(Optional.of("Spanish"));

        service.scanQueuedJobs();

        verify(converter).launchVideoConverter(any(), any(), any(), eq(List.of("spa", "es", "eng", "en")));
    }

    @Test
    void swapsOutputInBeforeRemovingAnything() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.RUNNING);
        Files.writeString(Path.of(job.getOutputFile()), "previous copy");
        Files.writeString(Path.of(job.getOutputFile() + ".partial~"), "converted");
        running(job, MediaJobStatus.SUCCEEDED);

        service.updateJobStatus();

        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals("converted", Files.readString(Path.of(job.getOutputFile())));
        assertFalse(new File(job.getInputFile()).exists());
        InOrder order = inOrder(eventService, jobRepository, kubernetesService);
        order.verify(eventService).handleConvertedFile(any(), any());
        order.verify(jobRepository).save(job);
        order.verify(kubernetesService).deleteJob(job.getJobId());
    }

    @Test
    void storesTheSubtitleOfTheOriginal() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.RUNNING);
        Files.writeString(Path.of(job.getOutputFile() + ".partial~"), "converted");
        Path subtitle = Files.writeString(Path.of(job.getOutputFile() + ".vtt.partial~"), "WEBVTT");
        running(job, MediaJobStatus.SUCCEEDED);

        service.updateJobStatus();

        assertEquals("SUCCEEDED", job.getStatus());
        assertFalse(Files.exists(subtitle));
        // After the entry was added, because that may queue a search that this replaces
        InOrder order = inOrder(eventService);
        order.verify(eventService).handleConvertedFile(any(), any());
        order.verify(eventService).handleEmbeddedSubtitle(argThat(path -> path.getAbsolutePath().equals(job.getOutputFile())), eq("WEBVTT"));
    }

    @Test
    void unusableSubtitleDoesNotFailTheConversion() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.RUNNING);
        Files.writeString(Path.of(job.getOutputFile() + ".partial~"), "converted");
        Files.writeString(Path.of(job.getOutputFile() + ".vtt.partial~"), "WEBVTT");
        running(job, MediaJobStatus.SUCCEEDED);
        doThrow(new IllegalStateException("can't store it")).when(eventService).handleEmbeddedSubtitle(any(), any());

        service.updateJobStatus();

        assertEquals("SUCCEEDED", job.getStatus());
        verify(kubernetesService).deleteJob(job.getJobId());
    }

    @Test
    void repeatsTheLastStepsAfterAnError() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.RUNNING);
        Files.writeString(Path.of(job.getOutputFile() + ".partial~"), "converted");
        running(job, MediaJobStatus.SUCCEEDED);
        doThrow(new IllegalStateException("database is down")).doNothing().when(eventService).handleConvertedFile(any(), any());

        service.updateJobStatus();
        assertEquals("RUNNING", job.getStatus());
        verify(kubernetesService, never()).deleteJob(any());

        service.updateJobStatus();
        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals("converted", Files.readString(Path.of(job.getOutputFile())));
        verify(kubernetesService).deleteJob(job.getJobId());
    }

    @Test
    void oneBrokenJobDoesNotStopTheOthers() throws Exception {
        MediaJob broken = job("Broken", MediaJobStatus.RUNNING);
        MediaJob fine = job("Fine", MediaJobStatus.RUNNING);
        Files.writeString(Path.of(fine.getOutputFile() + ".partial~"), "converted");
        when(jobRepository.findAllByStatusOrderByCreatedAsc("RUNNING")).thenReturn(List.of(broken, fine));
        when(kubernetesService.getJobStatus(broken.getJobId())).thenThrow(new IllegalStateException("broken"));
        when(kubernetesService.getJobStatus(fine.getJobId())).thenReturn(Optional.of(MediaJobStatus.SUCCEEDED));

        service.updateJobStatus();

        assertEquals("SUCCEEDED", fine.getStatus());
    }

    @Test
    void failedConversionKeepsOriginalAndPreviousCopy() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.RUNNING);
        Files.writeString(Path.of(job.getOutputFile()), "previous copy");
        Files.writeString(Path.of(job.getOutputFile() + ".partial~"), "half");
        Files.writeString(Path.of(job.getOutputFile() + ".vtt.partial~"), "WEBVTT");
        running(job, MediaJobStatus.FAILED);

        service.updateJobStatus();

        assertEquals("FAILED", job.getStatus());
        assertTrue(new File(job.getInputFile()).exists());
        assertEquals("previous copy", Files.readString(Path.of(job.getOutputFile())));
        assertFalse(new File(job.getOutputFile() + ".partial~").exists());
        assertFalse(new File(job.getOutputFile() + ".vtt.partial~").exists());
        verifyNoInteractions(eventService);
    }

    @Test
    void originalIsKeptWhenThereIsNoOutput() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.RUNNING);
        Path previousCopy = Files.writeString(Path.of(job.getOutputFile()), "previous copy");
        assertTrue(previousCopy.toFile().setLastModified(System.currentTimeMillis() - 86_400_000));
        running(job, MediaJobStatus.SUCCEEDED);

        service.updateJobStatus();

        assertEquals("FAILED", job.getStatus());
        assertTrue(new File(job.getInputFile()).exists());
        verifyNoInteractions(eventService);
    }

    @Test
    void lostJobIsConvertedAgain() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.RUNNING);
        running(job, null);

        service.updateJobStatus();
        assertEquals("RUNNING", job.getStatus());

        job.setUpdated(LocalDateTime.now().minusHours(1));
        service.updateJobStatus();
        assertEquals("QUEUED", job.getStatus());
    }

    @Test
    void uncheckedOutputOfALostJobIsNotPublished() throws Exception {
        MediaJob job = job("Movie", MediaJobStatus.RUNNING);
        job.setUpdated(LocalDateTime.now().minusHours(1));
        Files.writeString(Path.of(job.getOutputFile()), "previous copy");
        Files.writeString(Path.of(job.getOutputFile() + ".partial~"), "half");
        Files.delete(Path.of(job.getInputFile()));
        running(job, null);

        service.updateJobStatus();

        assertEquals("FAILED", job.getStatus());
        assertEquals("previous copy", Files.readString(Path.of(job.getOutputFile())));
        verifyNoInteractions(eventService);
    }

    @Test
    void waitsWhileTheDiskIsUnreachable() throws Exception {
        MediaJob finished = job("Finished", MediaJobStatus.RUNNING);
        MediaJob waiting = job("Waiting", MediaJobStatus.QUEUED);
        Files.writeString(Path.of(finished.getOutputFile() + ".partial~"), "converted");
        running(finished, MediaJobStatus.SUCCEEDED);
        queued(waiting);
        Path root = movies.getParent();
        Path offline = Files.move(root, root.resolveSibling("offline"));

        service.updateJobStatus();
        service.scanQueuedJobs();
        assertEquals("RUNNING", finished.getStatus());
        assertEquals("QUEUED", waiting.getStatus());
        verify(kubernetesService, never()).deleteJob(any());

        Files.move(offline, root);
        service.updateJobStatus();
        assertEquals("SUCCEEDED", finished.getStatus());
    }

    private MediaJob job(String title, MediaJobStatus status) throws Exception {
        Path input = Files.writeString(movies.resolve(title + ".mkv"), "original");
        LocalDateTime created = LocalDateTime.now().minusMinutes(5);
        return MediaJob.builder().id(nextId++).jobId("Movies-" + title + "-mkv").status(status.name())
                .inputFile(input.toString()).outputFile(movies.resolve(title + ".mp4").toString())
                .created(created).updated(created).build();
    }

    private void queued(MediaJob... jobs) {
        when(jobRepository.countAllByStatus("QUEUED")).thenReturn(jobs.length);
        when(jobRepository.findAllByStatusOrderByCreatedAsc("QUEUED")).thenReturn(List.of(jobs));
    }

    private void running(MediaJob job, MediaJobStatus kubernetesStatus) throws Exception {
        when(jobRepository.findAllByStatusOrderByCreatedAsc("RUNNING")).thenReturn(List.of(job));
        when(kubernetesService.getJobStatus(job.getJobId())).thenReturn(Optional.ofNullable(kubernetesStatus));
    }

    private MediaJobService newService(ServiceConfig config) {
        return new MediaJobService(jobRepository, kubernetesService, eventService, new SimpleMeterRegistry(), config,
                converter, mediaProvider);
    }
}
