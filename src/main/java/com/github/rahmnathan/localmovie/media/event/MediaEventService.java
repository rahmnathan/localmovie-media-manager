package com.github.rahmnathan.localmovie.media.event;

import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.media.MediaFileService;
import com.github.rahmnathan.localmovie.media.exception.InvalidMediaException;
import com.github.rahmnathan.localmovie.media.subtitle.SubtitleJobService;
import com.github.rahmnathan.localmovie.persistence.MediaPersistenceService;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFileEvent;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.File;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@Transactional
@AllArgsConstructor
public class MediaEventService {
    private final PushNotificationService notificationHandler;
    private final MediaPersistenceService persistenceService;
    private final MediaFileService mediaFileService;
    private final SubtitleJobService subtitleJobService;
    private final ServiceConfig serviceConfig;

    public void handleCreateEvent(MediaPath path) throws InvalidMediaException {
        log.info("Adding CREATE event to repository.");

        // Clean up existing events/metadata
        persistenceService.deleteAllByRelativePath(path.getRelativePath());

        MediaFile mediaFile = mediaFileService.loadMediaFile(path);
        MediaFileEvent event = new MediaFileEvent(MediaEventType.ENTRY_CREATE.getMovieEventString(), mediaFile, path.getRelativePath());
        persistenceService.saveEvent(event);

        // Queue subtitle fetch for streamable media with IMDB ID
        // This is separate from the regular media job processing because the subtitle API has limits
        if (Boolean.TRUE.equals(mediaFile.getStreamable()) && mediaFile.getMedia() != null) {
            String imdbId = mediaFile.getMedia().getImdbId();
            if (imdbId != null && !imdbId.isBlank()) {
                subtitleJobService.queueSubtitleFetch(mediaFile, imdbId);
            }
        }

        notificationHandler.sendPushNotifications(mediaFile.getMedia().getTitle(), mediaFile.getMediaFileId());
    }

    /**
     * Adds a converted file to the library. When it replaces an entry (a reconversion, or a new copy of the same
     * title), that entry is updated in place so its watch history and favorites are kept.
     */
    public void handleConvertedFile(MediaPath input, MediaPath output) throws InvalidMediaException {
        Optional<MediaFile> replaced = persistenceService.getMediaFileByPath(output);
        if (replaced.isPresent()) {
            persistenceService.relocate(output.getRelativePath(), output);
            // Possibly another release with different timing
            String imdbId = replaced.get().getMedia() == null ? null : replaced.get().getMedia().getImdbId();
            if (imdbId != null && !imdbId.isBlank()) {
                subtitleJobService.queueSubtitleFetch(replaced.get(), imdbId, true);
            }
        } else if (persistenceService.existsByPath(input.getRelativePath())) {
            persistenceService.relocate(input.getRelativePath(), output);
        } else {
            handleCreateEvent(output);
        }
    }

    /** Stores the subtitle that was inside the original of a converted file. */
    public void handleEmbeddedSubtitle(MediaPath output, String content) {
        persistenceService.getMediaFileByPath(output)
                .ifPresent(mediaFile -> subtitleJobService.saveEmbeddedSubtitle(mediaFile, content));
    }

    /**
     * Whether a file reported as new is already in the library, e.g. because its disk was offline for a while. For
     * folders any disk counts: a series can be spread over several, and recreating its entry would drop all episodes.
     */
    public boolean isUnchanged(MediaPath path) {
        return persistenceService.getMediaFileByPath(path)
                .filter(mediaFile -> !path.isStreamable() || (path.getAbsolutePath().equals(mediaFile.getAbsolutePath())
                        && mediaFile.getUpdated() != null
                        && !lastModified(new File(path.getAbsolutePath())).isAfter(mediaFile.getUpdated())))
                .isPresent();
    }

    /**
     * Handles a file that appeared on another disk than the one in the library.
     *
     * @return true if it is the same file, moved, and the library is up to date; false for a new copy of the title
     */
    public boolean relocateIfMoved(MediaPath path) {
        Optional<MediaFile> existing = persistenceService.getMediaFileByPath(path)
                .filter(mediaFile -> Boolean.TRUE.equals(mediaFile.getStreamable()))
                .filter(mediaFile -> !path.getAbsolutePath().equals(mediaFile.getAbsolutePath()))
                .filter(mediaFile -> isSameFile(new File(path.getAbsolutePath()), mediaFile));
        existing.ifPresent(mediaFile -> persistenceService.relocate(path.getRelativePath(), path));
        return existing.isPresent();
    }

    private static boolean isSameFile(File file, MediaFile mediaFile) {
        if (!file.exists()) {
            return false;
        }

        // While both exist (the first half of a move between disks) they have to be equally large.
        File current = mediaFile.getAbsolutePath() == null ? null : new File(mediaFile.getAbsolutePath());
        if (current != null && current.exists()) {
            return file.length() == current.length();
        }

        // Otherwise go by age: a move keeps the modification time, so it is older than the library entry. Not
        // compared to the entry's update time, because metadata refreshes change that long after the file was added.
        return mediaFile.getCreated() != null && lastModified(file).isBefore(mediaFile.getCreated());
    }

    private static LocalDateTime lastModified(File file) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(file.lastModified()), ZoneId.systemDefault());
    }

    /** Whether the title is still available from another disk, after updating the library to that location. */
    private boolean isAvailableElsewhere(MediaPath deleted) {
        Optional<MediaFile> mediaFile = persistenceService.getMediaFileByPath(deleted)
                .filter(file -> Boolean.TRUE.equals(file.getStreamable()));
        if (mediaFile.isEmpty() || deleted.getAbsolutePath() == null) {
            return false;
        }

        String current = mediaFile.get().getAbsolutePath();
        if (current != null && !current.equals(deleted.getAbsolutePath()) && new File(current).exists()) {
            return true;
        }

        return Optional.ofNullable(serviceConfig.getMediaPaths()).orElse(Set.of()).stream()
                .map(root -> MediaPath.safeParse(new File(root, deleted.getRelativePath()).getAbsolutePath()))
                .filter(Objects::nonNull)
                .anyMatch(this::relocateIfMoved);
    }

    public void handleDeleteEvent(MediaPath path) {
        if (isAvailableElsewhere(path)) {
            log.info("Deleted file is still available on another disk, keeping it in the library: {}", path);
            return;
        }

        String relativePath = path.getRelativePath();
        if (persistenceService.existsByPath(relativePath)) {
            log.info("Removing media from database - path: {}", relativePath);
            // Delete the exact path
            persistenceService.deleteAllByRelativePath(relativePath);
            // Also delete children (path + "/") to handle directory renames - this ensures
            // all children (seasons, episodes) are deleted when a series folder is removed
            // Using "/" suffix prevents matching "ShowName Extended" when deleting "ShowName"
            persistenceService.deleteAllByRelativePathPrefix(relativePath + "/");
        }

        MediaFileEvent event = new MediaFileEvent(MediaEventType.ENTRY_DELETE.getMovieEventString(), relativePath);
        persistenceService.saveEvent(event);
    }
}
