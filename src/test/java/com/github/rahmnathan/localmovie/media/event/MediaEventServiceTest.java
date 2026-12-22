package com.github.rahmnathan.localmovie.media.event;

import com.github.rahmnathan.localmovie.BaseIntegrationTest;
import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.media.MediaInitializer;
import com.github.rahmnathan.localmovie.media.exception.InvalidMediaException;
import com.github.rahmnathan.localmovie.persistence.MediaPersistenceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MediaEventServiceTest extends BaseIntegrationTest {
    private final MediaPersistenceService mediaPersistenceService;
    private final MediaEventService mediaEventService;

    @Autowired
    MediaEventServiceTest(MediaPersistenceService mediaPersistenceService, MediaEventService mediaEventService, MediaInitializer initializer) {
        this.mediaPersistenceService = mediaPersistenceService;
        this.mediaEventService = mediaEventService;

        try {
            initializer.getInitializationFuture().get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void handleCreateEventTest() throws InvalidMediaException {
        mediaEventService.handleCreateEvent(MediaPath.parse("src/test/resources/LocalMedia/Movies/300.mkv"));
        assertFalse(mediaPersistenceService.getMediaFileEvents(LocalDateTime.now().minusMinutes(1), Pageable.unpaged()).isEmpty());
    }

    @Test
    void handleDeleteEventTest() throws InvalidMediaException {
        MediaPath path = MediaPath.parse("/home/test/LocalMedia/Movies/Deleted Movie.mkv");
        mediaEventService.handleCreateEvent(path);
        assertTrue(mediaPersistenceService.getMediaFileByPath(path).isPresent());

        mediaEventService.handleDeleteEvent(path);

        assertFalse(mediaPersistenceService.getMediaFileByPath(path).isPresent());
    }

    @Test
    void handleDeleteEvent_keepsTitleThatIsStillOnAnotherDisk() throws InvalidMediaException {
        MediaPath path = MediaPath.parse("src/test/resources/LocalMedia/Movies/300.mkv");
        mediaEventService.handleCreateEvent(path);

        mediaEventService.handleDeleteEvent(MediaPath.parse("/home/test/LocalMedia/Movies/300.mkv"));

        assertTrue(mediaPersistenceService.getMediaFileByPath(path).isPresent());
    }
}
