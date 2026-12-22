package com.github.rahmnathan.localmovie.media.job;

import com.github.rahmnathan.localmovie.data.MediaJobStatus;
import io.fabric8.kubernetes.api.model.batch.v1.JobStatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class KubernetesServiceTest {

    private final KubernetesService kubernetesService = new KubernetesService(mock(KubernetesClient.class));

    @Test
    void failedPodIsNotAFailedJobWhileKubernetesRetries() {
        assertThat(KubernetesService.toStatus(new JobStatusBuilder().withFailed(1).withActive(1).build()))
                .isEqualTo(MediaJobStatus.RUNNING);
        assertThat(KubernetesService.toStatus(new JobStatusBuilder().withFailed(2)
                .addNewCondition().withType("Failed").withStatus("True").endCondition().build()))
                .isEqualTo(MediaJobStatus.FAILED);
        assertThat(KubernetesService.toStatus(new JobStatusBuilder().withFailed(1).withSucceeded(1).build()))
                .isEqualTo(MediaJobStatus.SUCCEEDED);
        assertThat(KubernetesService.toStatus(null)).isEqualTo(MediaJobStatus.RUNNING);
    }

    @Test
    void parsesFfmpegProgressEta() {
        String podLog = """
                frame=100
                out_time=00:10:00.000000
                speed=2.00x
                progress=continue
                """;

        Optional<Duration> eta = kubernetesService.parseETA(podLog, 1800L);

        assertThat(eta).contains(Duration.ofMinutes(10));
    }

    @Test
    void parsesFfmpegStatsEta() {
        String podLog = "frame=100 fps=50 q=28.0 size=1024kB time=00:05:00.00 bitrate=1024.0kbits/s speed=1.5x";

        Optional<Duration> eta = kubernetesService.parseETA(podLog, 1200L);

        assertThat(eta).contains(Duration.ofMinutes(10));
    }

    @Test
    void parsesFfmpegEtaFromLogDuration() {
        String podLog = """
                Input #0, matroska,webm, from 'input.mkv':
                  Duration: 00:30:00.00, start: 0.000000, bitrate: 1000 kb/s
                out_time=00:10:00.000000
                speed=2.00x
                """;

        Optional<Duration> eta = kubernetesService.parseETA(podLog, null);

        assertThat(eta).contains(Duration.ofMinutes(10));
    }
}
