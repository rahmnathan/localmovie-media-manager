package com.github.rahmnathan.localmovie.web;

import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.media.event.MediaEventService;
import com.github.rahmnathan.localmovie.persistence.MediaPersistenceService;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import com.github.rahmnathan.localmovie.BaseIntegrationTest;
import com.github.rahmnathan.localmovie.media.MediaInitializer;
import com.github.rahmnathan.localmovie.data.MediaFileDto;
import com.github.rahmnathan.localmovie.data.MediaRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MediaResourceTest extends BaseIntegrationTest {
    private final MediaResource mediaResource;

    @Autowired
    MediaResourceTest(MediaResource mediaResource, MediaInitializer initializer) {
        this.mediaResource = mediaResource;
        try {
            initializer.getInitializationFuture().get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Autowired
    MediaEventService eventService;
    @Autowired
    MediaPersistenceService persistenceService;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void getMediaTest() throws Exception {
        List<MediaFileDto> mediaFileList = mediaResource.getMedia(buildRequest(), new MockHttpServletResponse());
        assertFalse(mediaFileList.isEmpty());
        assertNotNull(mediaFileList.get(0).getSignedUrls());
        assertNotNull(mediaFileList.get(0).getSignedUrls().getPoster());
        assertTrue(mediaFileList.get(0).getSignedUrls().getPoster().contains("/localmovie/v1/signed/media/"));
        assertTrue(mediaFileList.get(0).getSignedUrls().getPoster().contains("sig="));
    }

    @Test
    void getMediaCountTest() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        mediaResource.getMediaCount(buildRequest(), response);

        assertTrue(response.getHeaderNames().contains("Count"));
    }

    @Test
    void getPosterTest() throws Exception {
        List<MediaFileDto> mediaFileList = mediaResource.getMedia(buildRequest(), new MockHttpServletResponse());

        var response = mediaResource.getPoster(mediaFileList.get(0).getMediaFileId());
        assertTrue(response.getStatusCode().is2xxSuccessful());
        assertNotNull(response.getBody());
    }

    @Test
    void demoUserOnlySeesTheDemoMovie() throws Exception {
        MediaFile demo = add("Big Buck Bunny");
        MediaFile real = add("Real Movie");
        long id = 900_001;
        jdbc.update("INSERT INTO media_user (id, user_id, version) VALUES (?, 'demouser', 0)", id);
        for (MediaFile mediaFile : List.of(demo, real)) {
            jdbc.update("INSERT INTO media_view (id, media_file_id, media_user_id, position, created, updated, version) VALUES (?, ?, ?, 60, now(), now(), 0)", ++id, mediaFile.getId(), 900_001);
            jdbc.update("INSERT INTO media_favorite (id, media_file_id, media_user_id, created, updated, version) VALUES (?, ?, ?, now(), now(), 0)", id, mediaFile.getId(), 900_001);
            jdbc.update("INSERT INTO media_recommendation (id, media_file_id, media_user_id, rank, created, updated, version) VALUES (?, ?, ?, 1, now(), now(), 0)", id, mediaFile.getId(), 900_001);
        }
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("demouser", null));
        try {
            for (String type : List.of("movies", "history", "favorites")) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                List<MediaFileDto> media = mediaResource.getMedia(new MediaRequest(null, null, 0, 20, null, null, null, type), response);
                assertEquals(List.of("Big Buck Bunny"), media.stream().map(m -> m.getMedia().getTitle()).toList(), type);
                assertEquals("1", response.getHeader("Count"), type);

                MockHttpServletResponse count = new MockHttpServletResponse();
                mediaResource.getMediaCount(new MediaRequest(null, null, 0, 20, null, null, null, type), count);
                assertEquals("1", count.getHeader("Count"), type);
            }
            assertEquals(List.of(demo.getMediaFileId()), mediaResource.getRecommendations().stream().map(r -> r.getMediaFile().getMediaFileId()).toList());

            assertTrue(mediaResource.getMedia(demo.getMediaFileId()).isPresent());
            assertTrue(mediaResource.getSignedUrls(demo.getMediaFileId()).getStatusCode().is2xxSuccessful());
            assertTrue(mediaResource.getMedia(real.getMediaFileId()).isEmpty());
            assertEquals(404, mediaResource.getSignedUrls(real.getMediaFileId()).getStatusCode().value());
            assertEquals(404, mediaResource.addFavorite(real.getMediaFileId()).getStatusCode().value());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private MediaFile add(String title) throws Exception {
        MediaPath path = MediaPath.parse("/home/test/LocalMedia/Movies/" + title + ".mp4");
        eventService.handleCreateEvent(path);
        return persistenceService.getMediaFileByPath(path).orElseThrow();
    }

    private MediaRequest buildRequest() {
        return new MediaRequest("Movies", "", 0, 100, null, null, null, "movies");
    }
}
