package com.github.rahmnathan.localmovie.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.github.rahmnathan.localmovie.data.MediaFileDto;
import com.github.rahmnathan.localmovie.data.RecommendationDto;
import com.github.rahmnathan.localmovie.data.SignedUrls;
import com.github.rahmnathan.localmovie.data.transformer.MediaFileTransformer;
import com.github.rahmnathan.localmovie.data.MediaRequest;
import com.github.rahmnathan.localmovie.media.recommendation.RecommendationService;
import com.github.rahmnathan.localmovie.persistence.MediaPersistenceService;

import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import com.github.rahmnathan.localmovie.persistence.MediaViewService;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import com.github.rahmnathan.localmovie.persistence.entity.MediaRecommendation;
import com.github.rahmnathan.localmovie.persistence.entity.MediaView;
import com.github.rahmnathan.localmovie.persistence.repository.MediaSubtitleRepository;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@Slf4j
@AllArgsConstructor
@RestController
@RequestMapping(value = "/localmovie/v1/media")
public class MediaResource {
    private static final String RESPONSE_HEADER_COUNT = "Count";
    // Name or id, depending on how the account signed in
    private static final Set<String> DEMO_USERS = Set.of("demouser", "def8e370-c7e6-4fc8-9301-7a40765927db");
    private static final String DEMO_TITLE = "big buck bunny";
    private final MediaPersistenceService persistenceService;
    private final SecurityService securityService;
    private final MediaSubtitleRepository subtitleRepository;
    private final MediaViewService mediaViewService;
    private final RecommendationService recommendationService;

    @PostMapping(produces= MediaType.APPLICATION_JSON_VALUE, consumes = MediaType.APPLICATION_JSON_VALUE)
    public List<MediaFileDto> getMedia(@RequestBody @Valid MediaRequest mediaRequest, HttpServletResponse response) {
        log.info("Received request: {}", mediaRequest.toString());

        if (isDemoUser()) {
            List<MediaFileDto> demoMedia = getDemoMedia(mediaRequest);
            demoMedia.forEach(this::addSignedPosterUrl);
            response.setHeader(RESPONSE_HEADER_COUNT, String.valueOf(demoMedia.size()));
            return demoMedia;
        }

        if (mediaRequest.getPage() == 0) {
            getMediaCount(mediaRequest, response);
        }

        log.info("Loading media files for webapp.");
        List<MediaFileDto> mediaFiles = persistenceService.getMediaFileDtos(mediaRequest);
        mediaFiles.forEach(this::addSignedPosterUrl);
        log.info("Returning media list. Size: {}", mediaFiles.size());
        return mediaFiles;
    }

    @GetMapping(value = "/{mediaFileId}", produces= MediaType.APPLICATION_JSON_VALUE)
    public Optional<MediaFileDto> getMedia(@PathVariable("mediaFileId") String mediaFileId) {
        log.info("Received media request for id - {}", mediaFileId);
        return persistenceService.getMediaFileDtoById(mediaFileId)
                .filter(mediaFile -> !isDemoUser() || isDemoMedia(mediaFile))
                .map(this::addSignedPosterUrl);
    }

    /** The episode to play after this one; 204 when there is none. */
    @GetMapping(value = "/{mediaFileId}/next", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MediaFileDto> getNextEpisode(@PathVariable("mediaFileId") String mediaFileId) {
        return persistenceService.getNextEpisode(mediaFileId)
                .filter(mediaFile -> !isDemoUser() || isDemoMedia(mediaFile))
                .map(this::addSignedPosterUrl)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping(value = "/count")
    public void getMediaCount(@RequestBody MediaRequest mediaRequest, HttpServletResponse response){
        log.info("Received count request: {}", mediaRequest);

        long count = isDemoUser() ? getDemoMedia(mediaRequest).size() : persistenceService.countMediaFiles(mediaRequest);

        log.info("Returning count of - {}", count);
        response.setHeader(RESPONSE_HEADER_COUNT, String.valueOf(count));
    }

    @GetMapping(value = "/{mediaFileId}/url/signed")
    public ResponseEntity<SignedUrls> getSignedUrls(@PathVariable("mediaFileId") String mediaFileId) {
        log.info("Received request to generate stream url - {}", mediaFileId);

        Optional<MediaFile> mediaFilePath = persistenceService.findByMediaFileId(mediaFileId);
        if(mediaFilePath.isEmpty() || isHiddenFromUser(mediaFileId)){
            log.warn("Media file not found for id.");
            return ResponseEntity.notFound().build();
        }

        boolean hasSubtitle = subtitleRepository.existsByMediaFileUuid(mediaFileId);
        String streamContentType = MediaTypeFactory.getMediaType(mediaFilePath.get().getFileName())
                .map(MediaType::toString)
                .orElse(MediaType.APPLICATION_OCTET_STREAM_VALUE);

        try {
            return ResponseEntity.ok(securityService.generateSignedUrls(mediaFileId, getUsername(), hasSubtitle, streamContentType));
        } catch (JsonProcessingException e) {
            log.error("Failed to generate signed URLs.", e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping(path = "/{mediaFileId}/poster")
    public ResponseEntity<byte[]> getPoster(@PathVariable("mediaFileId") String id) {
        log.info("Streaming poster - {}", id);
        byte[] image = isHiddenFromUser(id) ? null : persistenceService.getMediaImageById(id);
        if (image == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .header("Cache-Control", "public, max-age=86400") // Cache for 24 hours
                .header("Content-Type", "image/jpeg")
                .body(image);
    }

    @PostMapping(path = "/{mediaFileId}/favorite")
    public ResponseEntity<Void> addFavorite(@PathVariable("mediaFileId") String mediaFileId) {
        log.info("Adding favorite - {}", mediaFileId);
        if (isHiddenFromUser(mediaFileId)) {
            return ResponseEntity.notFound().build();
        }
        persistenceService.addFavorite(mediaFileId);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping(path = "/{mediaFileId}/favorite")
    public ResponseEntity<Void> removeFavorite(@PathVariable("mediaFileId") String mediaFileId) {
        log.info("Removing favorite - {}", mediaFileId);
        persistenceService.removeFavorite(mediaFileId);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping(path = "/history")
    public ResponseEntity<Void> clearHistory() {
        log.info("Clearing history");
        mediaViewService.clearHistory();
        return ResponseEntity.ok().build();
    }

    @DeleteMapping(path = "/{mediaFileId}/history")
    public ResponseEntity<Void> removeFromHistory(@PathVariable("mediaFileId") String mediaFileId) {
        log.info("Removing from history - {}", mediaFileId);
        mediaViewService.removeFromHistory(mediaFileId);
        return ResponseEntity.ok().build();
    }

    @GetMapping(path = "/recommendations", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<RecommendationDto> getRecommendations() {
        String userId = getUsername();
        log.info("Getting recommendations for user - {}", userId);

        List<MediaRecommendation> recommendations = recommendationService.getRecommendationsForUser(userId);
        Map<String, MediaView> userViews = persistenceService.findCurrentUserViewsByMediaFileIds(
                recommendations.stream().map(rec -> rec.getMediaFile().getMediaFileId()).toList()
        );

        return recommendations.stream()
                .map(rec -> {
                    MediaFileDto mediaFile = MediaFileTransformer.toMediaFileDto(
                            rec.getMediaFile(),
                            userViews.get(rec.getMediaFile().getMediaFileId())
                    );
                    addSignedPosterUrl(mediaFile);
                    return RecommendationDto.builder()
                            .mediaFile(mediaFile)
                            .reason(rec.getReason())
                            .rank(rec.getRank())
                            .build();
                })
                .filter(recommendation -> !isDemoUser() || isDemoMedia(recommendation.getMediaFile()))
                .toList();
    }

    private MediaFileDto addSignedPosterUrl(MediaFileDto mediaFile) {
        mediaFile.setSignedUrls(securityService.generateSignedPosterUrl(mediaFile.getMediaFileId()));
        return mediaFile;
    }

    private boolean isDemoUser() {
        return DEMO_USERS.contains(getUsername().toLowerCase(Locale.ROOT));
    }

    private static boolean isDemoMedia(MediaFileDto mediaFile) {
        return mediaFile.getMedia() != null && mediaFile.getMedia().getTitle() != null
                && mediaFile.getMedia().getTitle().toLowerCase(Locale.ROOT).contains(DEMO_TITLE);
    }

    private boolean isHiddenFromUser(String mediaFileId) {
        return isDemoUser() && persistenceService.getMediaFileDtoById(mediaFileId).filter(MediaResource::isDemoMedia).isEmpty();
    }

    /** What the demo account gets for any list, including history and favorites, which ignore the search text. */
    private List<MediaFileDto> getDemoMedia(MediaRequest mediaRequest) {
        if (mediaRequest.getPage() > 0) {
            return List.of();
        }
        mediaRequest.setQ(DEMO_TITLE);
        mediaRequest.setPageSize(100);
        return persistenceService.getMediaFileDtos(mediaRequest).stream().filter(MediaResource::isDemoMedia).toList();
    }

    private String getUsername(){
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if(authentication != null){
            return authentication.getName();
        }

        return "movieuser";
    }
}
