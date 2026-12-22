package com.github.rahmnathan.localmovie.media;

import com.github.rahmnathan.localmovie.BaseIntegrationTest;
import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.media.event.MediaEventMonitor;
import com.github.rahmnathan.localmovie.media.event.MediaEventService;
import com.github.rahmnathan.localmovie.persistence.MediaPersistenceService;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import com.github.rahmnathan.localmovie.persistence.repository.MediaJobRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Moved, replaced and missed files, against a real database. */
class LibrarySyncTest extends BaseIntegrationTest {
    @Autowired
    MediaInitializer initializer;
    @Autowired
    MediaEventService eventService;
    @Autowired
    MediaEventMonitor eventMonitor;
    @Autowired
    MediaPersistenceService persistenceService;
    @Autowired
    MediaJobRepository jobRepository;
    @Autowired
    ServiceConfig serviceConfig;
    @Autowired
    JdbcTemplate jdbc;

    @TempDir
    Path tempDir;
    private Path disk1;
    private Path disk2;
    private Set<String> originalPaths;

    @BeforeEach
    void setUp() throws Exception {
        initializer.getInitializationFuture().get();
        disk1 = Files.createDirectories(tempDir.resolve("1/LocalMedia/Movies"));
        disk2 = Files.createDirectories(tempDir.resolve("2/LocalMedia/Movies"));
        ReflectionTestUtils.setField(eventMonitor, "writeCheckInterval", Duration.ofMillis(200));
        originalPaths = serviceConfig.getMediaPaths();
        serviceConfig.setMediaPaths(new LinkedHashSet<>(List.of(disk1.getParent().toString(), disk2.getParent().toString())));
    }

    @AfterEach
    void tearDown() {
        serviceConfig.setMediaPaths(originalPaths);
        serviceConfig.getConversionService().setEnabled(false);
    }

    @Test
    void movedFileKeepsItsHistory() throws Exception {
        String title = title();
        Path file = Files.writeString(disk1.resolve(title + ".mp4"), "media");
        MediaFile before = addWithHistory(file);
        Path moved = Files.move(file, disk2.resolve(title + ".mp4"));

        initializer.syncLibrary();

        MediaFile after = find(moved);
        assertThat(after.getAbsolutePath()).isEqualTo(moved.toString());
        assertThat(after.getMediaFileId()).isEqualTo(before.getMediaFileId());
        assertThat(historyCount(after)).isEqualTo(2);
    }

    @Test
    void moveSeenByTheDirectoryMonitorKeepsHistory() throws Exception {
        String title = title();
        Path file = Files.writeString(disk1.resolve(title + ".mp4"), "media");
        MediaFile before = addWithHistory(file);
        Path moved = Files.move(file, disk2.resolve(title + ".mp4"));

        eventService.handleDeleteEvent(MediaPath.parse(file.toString()));

        assertThat(find(moved).getAbsolutePath()).isEqualTo(moved.toString());
        assertThat(historyCount(before)).isEqualTo(2);
    }

    @Test
    void entriesWithoutFileAreKept() throws Exception {
        Path file = Files.writeString(disk1.resolve(title() + ".mp4"), "media");
        addWithHistory(file);
        Files.delete(file);

        initializer.syncLibrary();

        assertThat(find(file)).isNotNull();
    }

    @Test
    void reconvertedFileKeepsItsHistory() throws Exception {
        String title = title();
        Path input = Files.writeString(disk1.resolve(title + ".mp4"), "media");
        MediaFile before = addWithHistory(input);
        MediaPath output = MediaPath.parse(disk1.resolve(title + ".mkv").toString());

        eventService.handleConvertedFile(MediaPath.parse(input.toString()), output);
        eventService.handleDeleteEvent(MediaPath.parse(input.toString()));

        MediaFile after = persistenceService.getMediaFileByPath(output).orElseThrow();
        assertThat(after.getMediaFileId()).isEqualTo(before.getMediaFileId());
        assertThat(after.getFileName()).isEqualTo(title + ".mkv");
        assertThat(historyCount(after)).isEqualTo(2);
        assertThat(persistenceService.existsByPath("Movies/" + title + ".mp4")).isFalse();
    }

    @Test
    void newCopyOfATitleKeepsItsHistory() throws Exception {
        String title = title();
        Path current = Files.writeString(disk1.resolve(title + ".mp4"), "media");
        MediaFile before = addWithHistory(current);
        MediaPath output = MediaPath.parse(disk2.resolve(title + ".mp4").toString());

        eventService.handleConvertedFile(MediaPath.parse(disk2.resolve(title + ".mkv").toString()), output);

        MediaFile after = persistenceService.getMediaFileByPath(output).orElseThrow();
        assertThat(after.getMediaFileId()).isEqualTo(before.getMediaFileId());
        assertThat(after.getAbsolutePath()).isEqualTo(output.getAbsolutePath());
        assertThat(historyCount(after)).isEqualTo(2);
    }

    @Test
    void favoriteTitleCanBeDeleted() throws Exception {
        Path file = Files.writeString(disk1.resolve(title() + ".mp4"), "media");
        addWithHistory(file);
        Files.delete(file);

        eventService.handleDeleteEvent(MediaPath.parse(file.toString()));

        assertThat(persistenceService.getMediaFileByPath(MediaPath.parse(file.toString()))).isEmpty();
    }

    @Test
    void fileAddedWhileTheAppWasDownIsConverted() throws Exception {
        serviceConfig.getConversionService().setEnabled(true);
        Path file = Files.writeString(disk1.resolve(title() + ".mkv"), "media");

        initializer.syncLibrary();

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(jobRepository.findAllByInputFileOrOutputFile(file.toString(), file.toString())).hasSize(1));
        assertThat(persistenceService.existsByPath("Movies/" + file.getFileName())).isFalse();

        initializer.syncLibrary();
        Thread.sleep(500);
        assertThat(jobRepository.findAllByInputFileOrOutputFile(file.toString(), file.toString())).hasSize(1);

        // A failed conversion is not tried again: the original is added as it is.
        jdbc.update("UPDATE media_job SET status = 'FAILED' WHERE input_file = ?", file.toString());
        initializer.syncLibrary();
        assertThat(jobRepository.findAllByInputFileOrOutputFile(file.toString(), file.toString())).hasSize(1);
        assertThat(persistenceService.existsByPath("Movies/" + file.getFileName())).isTrue();
    }

    @Test
    void unreachableDiskDoesNotRemoveTitles() throws Exception {
        Path file = Files.writeString(disk1.resolve(title() + ".mp4"), "media");
        MediaFile before = addWithHistory(file);
        Path root = disk1.getParent();
        Path offline = Files.move(root, root.resolveSibling("offline"));

        eventMonitor.directoryModified(StandardWatchEventKinds.ENTRY_DELETE, file.toFile());
        assertThat(historyCount(before)).isEqualTo(2);

        // The monitor reports every file as new once the disk is back
        serviceConfig.getConversionService().setEnabled(true);
        Files.move(offline, root);
        eventMonitor.directoryModified(StandardWatchEventKinds.ENTRY_CREATE, file.toFile());

        assertThat(jobRepository.findAllByInputFileOrOutputFile(file.toString(), file.toString())).isEmpty();
        assertThat(find(file).getMediaFileId()).isEqualTo(before.getMediaFileId());
    }

    @Test
    void newCopyWithOldTimestampIsNotMistakenForAMove() throws Exception {
        String title = title();
        Path current = Files.writeString(disk1.resolve(title + ".mp4"), "media");
        addWithHistory(current);
        Path newCopy = Files.writeString(disk2.resolve(title + ".mp4"), "another release");
        assertThat(newCopy.toFile().setLastModified(System.currentTimeMillis() - 86_400_000)).isTrue();

        assertThat(eventService.relocateIfMoved(MediaPath.parse(newCopy.toString()))).isFalse();
        assertThat(find(current).getAbsolutePath()).isEqualTo(current.toString());
    }

    @Test
    void seriesFolderOnAnotherDiskKeepsItsEpisodes() throws Exception {
        String season = "Series/" + title() + "/Season 1";
        Path episode = Files.createDirectories(disk1.resolveSibling(season)).resolve("S01E01.mp4");
        MediaFile before = addWithHistory(Files.writeString(episode, "media"));
        Path sameSeason = Files.createDirectories(disk2.resolveSibling(season));

        eventMonitor.directoryModified(StandardWatchEventKinds.ENTRY_CREATE, sameSeason.getParent().toFile());
        eventMonitor.directoryModified(StandardWatchEventKinds.ENTRY_CREATE, sameSeason.toFile());

        assertThat(find(episode).getMediaFileId()).isEqualTo(before.getMediaFileId());
        assertThat(historyCount(before)).isEqualTo(2);
    }

    private static String title() {
        return "Movie " + UUID.randomUUID();
    }

    private MediaFile find(Path file) throws Exception {
        return persistenceService.getMediaFileByPath(MediaPath.parse(file.toString())).orElseThrow();
    }

    /** One view and one favorite: both belong to the entry and are lost when it is recreated. */
    private MediaFile addWithHistory(Path file) throws Exception {
        eventService.handleCreateEvent(MediaPath.parse(file.toString()));
        MediaFile mediaFile = find(file);
        long id = Math.abs(UUID.randomUUID().getMostSignificantBits());
        jdbc.update("INSERT INTO media_user (id, user_id, version) VALUES (?, ?, 0)", id, "user-" + id);
        jdbc.update("INSERT INTO media_view (id, media_file_id, media_user_id, position, version) VALUES (?, ?, ?, 60, 0)", id, mediaFile.getId(), id);
        jdbc.update("INSERT INTO media_favorite (id, media_file_id, media_user_id, version) VALUES (?, ?, ?, 0)", id, mediaFile.getId(), id);
        return mediaFile;
    }

    private int historyCount(MediaFile mediaFile) {
        return jdbc.queryForObject("SELECT (SELECT count(*) FROM media_view WHERE media_file_id = ?)"
                + " + (SELECT count(*) FROM media_favorite WHERE media_file_id = ?)", Integer.class, mediaFile.getId(), mediaFile.getId());
    }
}
