package com.github.rahmnathan.localmovie.media.job;

import com.github.rahmnathan.localmovie.BaseIntegrationTest;
import com.github.rahmnathan.localmovie.media.MediaInitializer;
import com.github.rahmnathan.localmovie.media.event.MediaEventService;
import com.github.rahmnathan.localmovie.data.MediaJobStatus;
import com.github.rahmnathan.localmovie.persistence.entity.MediaJob;
import com.github.rahmnathan.localmovie.persistence.repository.MediaJobRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MediaJobServiceTest extends BaseIntegrationTest {

    @MockitoBean
    KubernetesService kubernetesService;

    @MockitoBean
    MediaEventService mediaEventService;

    @MockitoBean
    FfmpegVideoConverter ffmpegVideoConverter;

    private final MediaJobService mediaJobService;
    private final MediaJobRepository jobRepository;

    @Autowired
    MediaJobServiceTest(MediaJobService mediaJobService, MediaJobRepository jobRepository, MediaInitializer initializer) {
        this.mediaJobService = mediaJobService;
        this.jobRepository = jobRepository;

        try {
            initializer.getInitializationFuture().get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void testLaunchQueuedJob() throws Exception {
        Path inputFile = Files.createTempFile("localmovies-test-input-file", ".mkv");
        MediaJob mediaJob = MediaJob.builder()
                .inputFile(inputFile.toString())
                .outputFile("output-path")
                .jobId("job-id")
                .status(MediaJobStatus.QUEUED.name())
                .build();

        jobRepository.save(mediaJob);

        mediaJobService.scanQueuedJobs();

        ArgumentCaptor<File> outputCaptor = ArgumentCaptor.forClass(File.class);
        verify(ffmpegVideoConverter).launchVideoConverter(eq("job-id"), any(), outputCaptor.capture(), anyList());
        assertEquals("output-path.partial~", outputCaptor.getValue().getPath());
    }

    @Test
    void testLaunchQueuedJob_marksFailedWhenConverterLaunchFails() throws Exception {
        Path finalOutputFile = Files.createTempFile("localmovies-existing-output", ".mp4");
        Files.writeString(finalOutputFile, "existing");
        MediaJob mediaJob = MediaJob.builder()
                .inputFile(Files.createTempFile("localmovies-test-input-file", ".mkv").toString())
                .outputFile(finalOutputFile.toString())
                .jobId("failed-launch-job")
                                .status(MediaJobStatus.QUEUED.name())
                .build();
        jobRepository.save(mediaJob);
        doThrow(new IOException("Could not find localmovies pod"))
                .when(ffmpegVideoConverter).launchVideoConverter(eq("failed-launch-job"), any(), any(), anyList());

        mediaJobService.scanQueuedJobs();

        MediaJob savedJob = jobRepository.findAllByStatusOrderByCreatedAsc(MediaJobStatus.FAILED.name())
                .stream()
                .filter(job -> "failed-launch-job".equals(job.getJobId()))
                .findFirst()
                .orElseThrow();
        assertEquals(MediaJobStatus.FAILED.name(), savedJob.getStatus());
        assertEquals("existing", Files.readString(finalOutputFile));
    }

    @Test
    void testUpdateJobStatus() throws Exception {
        Path inputFile = Files.createTempFile("localmovies-test-input-file", ".txt");
        Path finalOutputFile = Files.createTempFile("localmovies-test-output-file", ".mp4");
        Path stagingOutputFile = Path.of(finalOutputFile + ".partial~");
        Files.writeString(stagingOutputFile, "converted");

        MediaJob mediaJob = MediaJob.builder()
                .inputFile(inputFile.toString())
                .outputFile(finalOutputFile.toString())
                .jobId("job-id")
                                .status(MediaJobStatus.RUNNING.name())
                .build();

        jobRepository.save(mediaJob);

        when(kubernetesService.getJobStatus("job-id")).thenReturn(Optional.of(MediaJobStatus.SUCCEEDED));

        mediaJobService.updateJobStatus();

        verify(kubernetesService).deleteJob("job-id");
        assertEquals("converted", Files.readString(finalOutputFile));
        assertTrue(Files.notExists(stagingOutputFile));
    }

    @Test
    void testRecordETAs() throws Exception {
        MediaJob mediaJob = MediaJob.builder()
                .inputFile("/tmp/LocalMedia/localmovies-test-input-file.txt")
                .outputFile("/tmp/LocalMedia/localmovies-test-input-file.txt")
                .jobId("job-id2")
                                .status(MediaJobStatus.RUNNING.name())
                .build();

        jobRepository.save(mediaJob);

        when(kubernetesService.getETA("job-id2")).thenReturn(Optional.of(Duration.of(1, ChronoUnit.MINUTES)));

        mediaJobService.extractAndRecordETAs();

        verify(kubernetesService).getETA("job-id2");
    }
}
