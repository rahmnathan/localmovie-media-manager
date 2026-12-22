package com.github.rahmnathan.localmovie.media.job;

import io.fabric8.kubernetes.api.model.*;
import io.fabric8.kubernetes.api.model.batch.v1.Job;
import io.fabric8.kubernetes.api.model.batch.v1.JobBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * FFmpeg-based video converter with EBU R128 loudness normalization.
 *
 * Produces Chromecast-compatible output:
 * - Video: H.264 High Profile Level 4.1 (compatible with all Chromecast generations)
 * - Audio: AAC stereo with loudnorm filter for consistent volume levels
 * - Container: MP4 with faststart for streaming
 *
 * The work is done by conversion/convert.sh, which also picks the audio track and checks the output: the job only
 * succeeds when the output is complete, so the original can be deleted afterwards.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FfmpegVideoConverter {

    private static final String JOB_ID_LABEL = "jobId";
    // 9.1-cli-ls95. Pinned: convert.sh was tested against this build.
    private static final String FFMPEG_IMAGE = "linuxserver/ffmpeg@sha256:b29672f46e7000720b90989f317688b01e815c395ebc1c1e82ebcecc95defa61";
    // Leftovers are removed by Kubernetes; long enough to survive the app being down for a while.
    private static final int JOB_TTL_SECONDS = 3 * 24 * 3600;
    private static final int OUTPUT_REJECTED_EXIT_CODE = 65; // see convert.sh
    private static final String CONVERT_SCRIPT = loadScript();

    private final KubernetesClient kubernetesClient;

    /**
     * @param audioLanguages preferred audio language codes, best first
     */
    public void launchVideoConverter(String jobId, File inputFile, File outputFile, List<String> audioLanguages) throws IOException {
        String namespace = getNamespace();

        Optional<Pod> localmoviesPodOptional = kubernetesClient.pods().inNamespace(namespace).list().getItems().stream()
                .filter(pod -> "localmovies".equalsIgnoreCase(labelValue(pod, "app")))
                .findAny();

        if (localmoviesPodOptional.isEmpty()) {
            throw new IOException("Could not find localmovies pod to copy volume mounts from");
        }

        String podName = "ffmpeg-" + UUID.randomUUID();

        log.info("Creating FFmpeg job with name: {}", podName);

        List<Volume> volumes = localmoviesPodOptional.get().getSpec().getVolumes().stream()
                .filter(volume -> volume.getName().startsWith("media"))
                .toList();

        List<VolumeMount> volumeMounts = localmoviesPodOptional.get().getSpec().getContainers().stream()
                .filter(container -> "localmovies".equalsIgnoreCase(container.getName()))
                .findAny()
                .orElseThrow(() -> new IOException("Could not find localmovies container to copy volume mounts from"))
                .getVolumeMounts().stream()
                .filter(volumeMount -> volumeMount.getName().startsWith("media"))
                .toList();

        ResourceRequirements resources = new ResourceRequirements(
                new ArrayList<>(),
                Map.of("cpu", Quantity.parse("8"),
                        "memory", Quantity.parse("8Gi")),
                Map.of("cpu", Quantity.parse("4"),
                        "memory", Quantity.parse("4Gi"))
        );

        Job job = new JobBuilder()
                .withApiVersion("batch/v1")
                .withNewMetadata()
                    .withName(podName)
                    .withLabels(Map.of(
                            "app", "ffmpeg",
                            JOB_ID_LABEL, jobId)
                    )
                .endMetadata()
                .withNewSpec()
                    .withBackoffLimit(1)
                    // Converting again would give the same output, hours later
                    .withNewPodFailurePolicy()
                        .addNewRule()
                            .withAction("FailJob")
                            .withNewOnExitCodes().withOperator("In").withValues(OUTPUT_REJECTED_EXIT_CODE).endOnExitCodes()
                        .endRule()
                    .endPodFailurePolicy()
                    .withTtlSecondsAfterFinished(JOB_TTL_SECONDS)
                    .withNewTemplate()
                        .withNewSpec()
                            .addNewContainer()
                                .withName(podName)
                                .withImage(FFMPEG_IMAGE)
                                .withImagePullPolicy("IfNotPresent")
                                .withCommand("bash", "-c", CONVERT_SCRIPT, "convert.sh")
                                .withArgs(inputFile.getAbsolutePath(), outputFile.getAbsolutePath(), String.join(",", audioLanguages))
                                .withVolumeMounts(volumeMounts)
                                .withResources(resources)
                            .endContainer()
                            .withVolumes(volumes)
                            .withRestartPolicy("Never")
                        .endSpec()
                    .endTemplate()
                .endSpec()
                .build();

        kubernetesClient.batch().v1().jobs().inNamespace(namespace).resource(job).create();
    }

    private String getNamespace() throws IOException {
        Path namespaceFile = Path.of("/var/run/secrets/kubernetes.io/serviceaccount/namespace");
        if (namespaceFile.toFile().exists()) {
            return Files.readString(namespaceFile).trim();
        }
        return "localmovies";
    }

    private String labelValue(Pod pod, String label) {
        if (pod.getMetadata() == null || pod.getMetadata().getLabels() == null) {
            return null;
        }

        return pod.getMetadata().getLabels().get(label);
    }

    private static String loadScript() {
        try (InputStream script = FfmpegVideoConverter.class.getResourceAsStream("/conversion/convert.sh")) {
            return new String(Objects.requireNonNull(script).readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
