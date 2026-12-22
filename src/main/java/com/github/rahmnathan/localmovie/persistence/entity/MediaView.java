package com.github.rahmnathan.localmovie.persistence.entity;

import lombok.*;

import jakarta.persistence.*;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Objects;

@Getter
@Setter
@ToString
@NoArgsConstructor
@Entity
@Table(indexes = @Index(name = "idx_media_view", columnList = "media_file_id,media_user_id", unique = true))
public class MediaView implements Serializable {

    @Id
    @GeneratedValue(strategy= GenerationType.AUTO, generator="media_view_sequence_generator")
    @SequenceGenerator(name="media_view_sequence_generator", sequenceName="MEDIA_VIEW_SEQUENCE")
    private Long id;

    /** Part of a title that counts as watched to the end; the rest is mostly credits. */
    private static final double FINISHED_FRACTION = 0.9;
    private static final double BARELY_STARTED_FRACTION = 0.05;

    private Double position;
    private Double duration;

    @ManyToOne(fetch = FetchType.EAGER)
    private MediaFile mediaFile;
    @ManyToOne(fetch = FetchType.EAGER)
    private MediaUser mediaUser;

    private LocalDateTime created;
    private LocalDateTime updated;

    /** Removed from "Continue watching" until it is watched again. */
    private boolean hidden;

    // Where this view was last watched from (overwritten on each position update)
    private String clientIp;
    private String userAgent;
    private String city;
    private String region;
    private String country;
    private Double latitude;
    private Double longitude;

    @Version
    private Long version;

    public MediaView(MediaFile mediaFile, MediaUser mediaUser, Double position, Double duration) {
        this.mediaFile = mediaFile;
        this.mediaUser = mediaUser;
        this.position = position;
        this.duration = duration;
    }

    public boolean isFinished() {
        return watchedFraction() >= FINISHED_FRACTION;
    }

    /** Opened and left again: says nothing about whether the user likes it. */
    public boolean isBarelyStarted() {
        double watched = watchedFraction();
        return watched >= 0 && watched < BARELY_STARTED_FRACTION;
    }

    /** -1 when the length is unknown. */
    private double watchedFraction() {
        Double length = duration;
        if ((length == null || length <= 0) && mediaFile.getMedia() != null && mediaFile.getMedia().getRuntimeMinutes() != null) {
            length = mediaFile.getMedia().getRuntimeMinutes() * 60.0;
        }
        return position == null || length == null || length <= 0 ? -1 : position / length;
    }

    @PrePersist
    public void setCreated(){
        created = LocalDateTime.now();
        updated = LocalDateTime.now();
    }

    @PreUpdate
    public void setUpdated(){
        updated = LocalDateTime.now();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        MediaView mediaView = (MediaView) o;
        return id != null && Objects.equals(id, mediaView.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }
}
