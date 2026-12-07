package com.github.rahmnathan.localmovie.web.admin;

import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.media.MediaUpdateService;
import com.github.rahmnathan.localmovie.media.omdb.MediaNotFoundException;
import com.github.rahmnathan.localmovie.media.omdb.MediaProvider;
import com.github.rahmnathan.localmovie.media.omdb.MediaType;
import com.github.rahmnathan.localmovie.media.omdb.MediaTypeMismatchException;
import com.github.rahmnathan.localmovie.media.recommendation.RecommendationJobService;
import com.github.rahmnathan.localmovie.media.subtitle.SubtitleJobService;
import com.github.rahmnathan.localmovie.persistence.MediaPersistenceService;
import com.github.rahmnathan.localmovie.persistence.entity.Media;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import com.github.rahmnathan.localmovie.persistence.entity.MediaImage;
import com.github.rahmnathan.localmovie.persistence.repository.MediaJobRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MediaAdminResourceTest {

    @Mock
    private MediaUpdateService updateService;
    @Mock
    private ServiceConfig serviceConfig;
    @Mock
    private RecommendationJobService recommendationJobService;
    @Mock
    private MediaPersistenceService persistenceService;
    @Mock
    private SubtitleJobService subtitleJobService;
    @Mock
    private MediaJobRepository mediaJobRepository;
    @Mock
    private MediaProvider mediaProvider;

    @Test
    void syncSubtitlesQueuesForcedSubtitleJob() {
        MediaFile mediaFile = MediaFile.builder()
                .id(1L)
                .mediaFileId("media-123")
                .streamable(true)
                .media(Media.builder().imdbId("tt1234567").build())
                .build();
        when(persistenceService.findByMediaFileId("media-123")).thenReturn(Optional.of(mediaFile));
        when(subtitleJobService.queueSubtitleFetch(mediaFile, "tt1234567", true)).thenReturn(true);

        var response = resource().syncSubtitles("media-123");

        assertEquals(HttpStatus.ACCEPTED, response.getStatusCode());
        verify(subtitleJobService).queueSubtitleFetch(mediaFile, "tt1234567", true);
    }

    @Test
    void syncSubtitlesReturnsNotFoundForUnknownMedia() {
        when(persistenceService.findByMediaFileId("missing")).thenReturn(Optional.empty());

        var response = resource().syncSubtitles("missing");

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    void matchMetadataReplacesWrongMatchInPlace() throws Exception {
        Media media = Media.builder().id(7L).mediaType(MediaType.MOVIE).title("Rogue One")
                .imdbId("tt22176242").imdbRating("N/A").releaseYear("2017").build();
        media.setImage(new MediaImage(new byte[]{1}, media));
        MediaFile mediaFile = MediaFile.builder().mediaFileId("media-1").streamable(true).media(media).build();
        Media matched = Media.builder().imdbId("tt3748528").imdbRating("7.8").releaseYear("2016")
                .genre("Action").plot("Rebels").actors("Felicity Jones").build();
        matched.setImage(new MediaImage(new byte[]{2}, matched));
        when(persistenceService.findByMediaFileId("media-1")).thenReturn(Optional.of(mediaFile));
        when(mediaProvider.getByImdbId("tt3748528", MediaType.MOVIE, "Rogue One")).thenReturn(matched);

        var response = resource().matchMetadata("media-1", matchRequest(" tt3748528 "));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(7L, media.getId());
        assertEquals("Rogue One", media.getTitle());
        assertEquals("tt3748528", media.getImdbId());
        assertEquals("7.8", media.getImdbRating());
        assertEquals("2016", media.getReleaseYear());
        assertArrayEquals(new byte[]{2}, media.getImage().getImage());
        verify(persistenceService).saveMediaFile(mediaFile);
        verify(subtitleJobService).queueSubtitleFetch(mediaFile, "tt3748528", true);
    }

    @Test
    void matchMetadataRejectsInvalidImdbId() {
        var response = resource().matchMetadata("media-1", matchRequest("3748528"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        verifyNoInteractions(persistenceService, mediaProvider);
    }

    @Test
    void matchMetadataRejectsEpisodes() {
        MediaFile mediaFile = MediaFile.builder().mediaFileId("ep-1")
                .media(Media.builder().mediaType(MediaType.EPISODE).build()).build();
        when(persistenceService.findByMediaFileId("ep-1")).thenReturn(Optional.of(mediaFile));

        var response = resource().matchMetadata("ep-1", matchRequest("tt0944947"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        verifyNoInteractions(mediaProvider);
    }

    @Test
    void matchMetadataReportsTypeMismatchAndUnknownIdWithoutSaving() throws Exception {
        Media media = Media.builder().mediaType(MediaType.MOVIE).title("Deadwood").build();
        MediaFile mediaFile = MediaFile.builder().mediaFileId("media-2").media(media).build();
        when(persistenceService.findByMediaFileId("media-2")).thenReturn(Optional.of(mediaFile));
        when(mediaProvider.getByImdbId("tt0348914", MediaType.MOVIE, "Deadwood"))
                .thenThrow(new MediaTypeMismatchException("series"));
        when(mediaProvider.getByImdbId("tt9999999", MediaType.MOVIE, "Deadwood"))
                .thenThrow(new MediaNotFoundException("Media not found."));

        assertEquals(HttpStatus.CONFLICT, resource().matchMetadata("media-2", matchRequest("tt0348914")).getStatusCode());
        assertEquals(422, resource().matchMetadata("media-2", matchRequest("tt9999999")).getStatusCode().value());
        verify(persistenceService, never()).saveMediaFile(any());
        verify(subtitleJobService, never()).queueSubtitleFetch(any(), anyString(), anyBoolean());
    }

    private static MediaAdminResource.MetadataMatchRequest matchRequest(String imdbId) {
        MediaAdminResource.MetadataMatchRequest request = new MediaAdminResource.MetadataMatchRequest();
        request.setImdbId(imdbId);
        return request;
    }

    private MediaAdminResource resource() {
        return new MediaAdminResource(
                updateService,
                serviceConfig,
                recommendationJobService,
                persistenceService,
                subtitleJobService,
                mediaJobRepository,
                mediaProvider);
    }
}
