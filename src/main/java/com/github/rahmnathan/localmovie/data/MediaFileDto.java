package com.github.rahmnathan.localmovie.data;

import com.github.rahmnathan.localmovie.media.omdb.MediaType;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;

import java.time.LocalDateTime;
import java.util.Set;

@Data
@Builder
public class MediaFileDto {
    private Long id;
    private String parentPath;
    private String path;
    private String fileName;
    private LocalDateTime created;
    private LocalDateTime updated;
    private String mediaFileId;
    private String absolutePath;
    private Set<MediaViewDto> mediaViews;
    private SignedUrls signedUrls;
    private boolean streamable;
    private boolean favorite;
    private MediaFileType mediaFileType;
    private MediaDto media;
    private ParentMediaDto parent;

    @Data
    @Builder
    public static class MediaDto {
        private Long id;
        private MediaType mediaType;
        @ToString.Exclude
        private byte[] image;
        private String title;
        private String imdbRating;
        private String imdbId;
        private String metaRating;
        private String releaseYear;
        /** Runtime in minutes; null when unknown. */
        private Integer runtimeMinutes;
        private String actors;
        private String plot;
        private String genre;
        private Integer number;
        private LocalDateTime created;
        private LocalDateTime updated;
    }

    @Data
    @Builder
    public static class MediaViewDto {
        private Long id;
        private Double position;
        private Double duration;
        private MediaUserDto mediaUser;
        private LocalDateTime created;
        private LocalDateTime updated;
    }

    @Data
    @Builder
    public static class MediaUserDto {
        private Long id;
        private String userId;
        private LocalDateTime created;
        private LocalDateTime updated;
    }

    /**
     * Lightweight parent reference for episode context (season/series info).
     * Recursive structure: episode.parent = season, season.parent = series.
     * Note: image is intentionally excluded to keep response size small.
     */
    @Data
    @Builder
    public static class ParentMediaDto {
        private String mediaFileId;
        private MediaFileType mediaFileType;
        private String title;
        private Integer number;
        private ParentMediaDto parent;
    }
}
