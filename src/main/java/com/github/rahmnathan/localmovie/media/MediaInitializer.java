package com.github.rahmnathan.localmovie.media;

import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.media.exception.InvalidMediaException;
import com.github.rahmnathan.localmovie.media.subtitle.SubtitleJobService;
import com.github.rahmnathan.localmovie.media.event.MediaEventMonitor;
import com.github.rahmnathan.localmovie.media.event.MediaJobArtifacts;
import com.github.rahmnathan.localmovie.persistence.MediaPersistenceService;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import com.github.rahmnathan.localmovie.persistence.repository.MediaFileRepository;
import com.github.rahmnathan.localmovie.persistence.repository.MediaJobRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.lang.NonNull;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.github.rahmnathan.localmovie.data.MediaPath.MEDIA_ROOT_FOLDER;
import static com.github.rahmnathan.localmovie.media.event.MediaEventMonitor.ACTIVE_STATUSES;

@Slf4j
@Service
@RequiredArgsConstructor
public class MediaInitializer {
    private final MediaFileService mediaFileService;
    private final MediaFileRepository mediaFileRepository;
    private final MediaJobRepository jobRepository;
    private final ServiceConfig serviceConfig;
    private final MeterRegistry meterRegistry;
    private final MediaService dataService;
    private final SubtitleJobService subtitleJobService;
    private final MediaPersistenceService persistenceService;
    private final MediaEventMonitor mediaEventMonitor;
    private int lastMissingCount;

    // Hold onto this for testing
    private ForkJoinTask<?> fileInitializationTask;

    @EventListener(ApplicationReadyEvent.class)
    public void initializeFileList() {
        try (ForkJoinPool customThreadPool = new ForkJoinPool(16)) {
            fileInitializationTask = customThreadPool.submit(() -> {
                long startTime = System.currentTimeMillis();

                syncLibrary(true);
                log.info("File list initialized.");

                meterRegistry.timer("localmovies.file-list-initialization").record(System.currentTimeMillis() - startTime, TimeUnit.MILLISECONDS);

                queueSubtitlesForExistingMedia();
            });
        }
    }

    /**
     * Compares the disks with the library, for changes the directory monitor can't see: files added or moved while
     * the app was down, or while an event failed.
     */
    @Scheduled(initialDelay = 15, fixedDelay = 15, timeUnit = TimeUnit.MINUTES)
    @SchedulerLock(name = "sync-library-lock")
    public void syncLibrary() {
        syncLibrary(false);
    }

    void syncLibrary(boolean startup) {
        Map<String, List<MediaPath>> onDisk = serviceConfig.getMediaPaths().stream()
                .parallel()
                .flatMap(this::streamDirectoryTree)
                .filter(path -> path.contains(MEDIA_ROOT_FOLDER))
                .flatMap(path -> listValidMediaPaths(path, startup))
                .filter(mediaPath -> !mediaPath.isIgnore())
                .collect(Collectors.groupingByConcurrent(MediaPath::getRelativePath));

        List<MediaFileRepository.Location> library = mediaFileRepository.findAllLocations();
        updateMovedFiles(library, onDisk);

        Set<String> knownPaths = library.stream().map(MediaFileRepository.Location::getPath).collect(Collectors.toSet());
        // A new installation adds the files as they are, instead of converting a whole library at once.
        boolean newLibrary = library.isEmpty();
        List<MediaPath> newFiles = onDisk.values().stream()
                .map(List::getFirst)
                .filter(mediaPath -> !knownPaths.contains(mediaPath.getRelativePath()))
                .filter(mediaPath -> !isActiveConversion(mediaPath))
                .toList();

        // Folders before the files in them: files saved in parallel would otherwise all try to add the same folder.
        Map<Integer, List<MediaPath>> filesToAdd = newFiles.stream()
                .filter(mediaPath -> newLibrary || !needsConversion(mediaPath))
                .collect(Collectors.groupingBy(mediaPath -> Path.of(mediaPath.getRelativePath()).getNameCount(), TreeMap::new, Collectors.toList()));
        filesToAdd.values().forEach(level -> level.parallelStream().forEach(this::addToLibrary));

        if (!newLibrary) {
            newFiles.stream().filter(this::needsConversion).forEach(this::convertInBackground);
        }
    }

    /** Never removes anything: a disk that isn't mounted looks the same as deleted files. */
    private void updateMovedFiles(List<MediaFileRepository.Location> library, Map<String, List<MediaPath>> onDisk) {
        List<String> missing = new ArrayList<>();
        for (MediaFileRepository.Location entry : library) {
            if (!Boolean.TRUE.equals(entry.getStreamable())) {
                continue;
            }

            List<MediaPath> files = onDisk.getOrDefault(entry.getPath(), List.of());
            if (files.isEmpty()) {
                missing.add(entry.getPath());
            } else if (files.stream().noneMatch(file -> file.getAbsolutePath().equals(entry.getAbsolutePath()))) {
                try {
                    persistenceService.relocate(entry.getPath(), files.getFirst());
                } catch (RuntimeException e) {
                    log.error("Failed to update location of {}", entry.getPath(), e);
                }
            }
        }

        if (missing.size() != lastMissingCount) {
            log.warn("{} library entries have no file on any disk, e.g. {}", missing.size(), missing.stream().limit(5).toList());
            lastMissingCount = missing.size();
        }
    }

    /** New videos are converted, unless a conversion already handled this file (its output, or a failed input). */
    private boolean needsConversion(MediaPath mediaPath) {
        if (!mediaPath.isStreamable() || !serviceConfig.getConversionService().isEnabled()) {
            return false;
        }

        String absolutePath = mediaPath.getAbsolutePath();
        LocalDateTime lastModified = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(new File(absolutePath).lastModified()), ZoneId.systemDefault());
        return jobRepository.findAllByInputFileOrOutputFile(absolutePath, absolutePath).stream()
                .noneMatch(job -> job.getUpdated() != null && !job.getUpdated().isBefore(lastModified));
    }

    private void addToLibrary(MediaPath mediaPath) {
        try {
            // Rechecked here because a conversion may have finished since the disks were read
            boolean convertedCopyExists = mediaPath.isStreamable() && mediaPath.getDestinationPath() != null
                    && dataService.existsInDatabase(MediaPath.parse(mediaPath.getDestinationPath()).getRelativePath());
            if (convertedCopyExists || dataService.existsInDatabase(mediaPath.getRelativePath())
                    || !new File(mediaPath.getAbsolutePath()).exists()) {
                return;
            }
            mediaFileRepository.save(buildMediaFile(mediaPath));
        } catch (Exception e) {
            log.error("Failed to save media: {}", mediaPath, e);
        }
    }

    /** Goes through the same steps as a file found by the directory monitor, which wait for unfinished copies. */
    private void convertInBackground(MediaPath mediaPath) {
        log.info("Found new file that was not seen by the directory monitor: {}", mediaPath);
        Thread.startVirtualThread(() -> {
            try {
                mediaEventMonitor.directoryModified(StandardWatchEventKinds.ENTRY_CREATE, new File(mediaPath.getAbsolutePath()));
            } catch (Exception e) {
                log.error("Failed to handle new file: {}", mediaPath, e);
            }
        });
    }

    private void queueSubtitlesForExistingMedia() {
        if (!serviceConfig.getOpensubtitles().isEnabled()) {
            return;
        }

        long startTime = System.currentTimeMillis();
        List<MediaFile> mediaFilesNeedingSubtitles = mediaFileRepository.findMediaFilesNeedingSubtitles();

        if (mediaFilesNeedingSubtitles.isEmpty()) {
            log.info("No existing media files need subtitles");
            return;
        }

        log.info("Found {} existing media files needing subtitles", mediaFilesNeedingSubtitles.size());

        int queued = 0;
        for (MediaFile mediaFile : mediaFilesNeedingSubtitles) {
            String imdbId = mediaFile.getMedia().getImdbId();
            if (subtitleJobService.queueSubtitleFetch(mediaFile, imdbId, false)) {
                queued++;
            }
        }

        log.info("Queued subtitle jobs for {} existing media files", queued);
        meterRegistry.timer("localmovies.subtitle-initialization").record(System.currentTimeMillis() - startTime, TimeUnit.MILLISECONDS);
    }

    private MediaFile buildMediaFile(MediaPath path) {
        MediaFile mediaFile = MediaFile.forPath(path)
                .media(dataService.loadMedia(path))
                .mediaFileId(UUID.randomUUID().toString())
                .build();

        MediaPath parentPath = path.getParentPath();
        if (parentPath != null) {
            MediaFile parent = mediaFileService.loadMediaFile(parentPath);
            mediaFile.setParent(parent);
        }

        return mediaFile;
    }

    private Stream<String> streamDirectoryTree(String path) {
        Set<String> paths = new HashSet<>();
        try {
            Files.walkFileTree(Path.of(path), new SimpleFileVisitor<>() {
                @NonNull
                @Override
                public FileVisitResult preVisitDirectory(@NonNull Path dir, @NonNull BasicFileAttributes attrs) {
                    log.debug("Found media directory: {}", dir);
                    paths.add(dir.toString());
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.error("Failure registering directory in directory monitor", e);
        }

        return paths.parallelStream();
    }

    private Stream<MediaPath> listValidMediaPaths(String absolutePath, boolean logInvalid) {
        File[] files = Optional.ofNullable(new File(absolutePath).listFiles()).orElse(new File[0]);
        log.debug("Found {} files at {}", files.length, absolutePath);
        return Set.of(files).parallelStream()
                .filter(file -> !file.getName().endsWith("partial~") && !MediaJobArtifacts.isSubtitleSyncArtifact(file))
                .map(file -> {
                    try {
                        return MediaPath.parse(file.getAbsolutePath());
                    } catch (InvalidMediaException e) {
                        if (logInvalid) {
                            log.warn("Invalid media file: {}", file.getAbsolutePath());
                        }
                        return null;
                    }
                })
                .filter(Objects::nonNull);
    }

    private boolean isActiveConversion(MediaPath mediaPath) {
        return jobRepository.existsByOutputFileAndStatusIn(mediaPath.getAbsolutePath(), ACTIVE_STATUSES) ||
                jobRepository.existsByInputFileAndStatusIn(mediaPath.getAbsolutePath(), ACTIVE_STATUSES);
    }

    public ForkJoinTask<?> getInitializationFuture() {
        return fileInitializationTask;
    }
}