package com.github.rahmnathan.localmovie.persistence.repository;

import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;

@Repository
public interface MediaFileRepository extends CrudRepository<MediaFile, String> {
    Optional<MediaFile> findByPath(String path);
    boolean existsByPath(String path);
    void deleteByPath(String path);
    void deleteByPathStartingWith(String pathPrefix);
    Optional<MediaFile> findByMediaFileId(String id);

    interface Location {
        String getPath();
        String getAbsolutePath();
        Boolean getStreamable();
    }

    @Query("SELECT mf.path AS path, mf.absolutePath AS absolutePath, mf.streamable AS streamable FROM MediaFile mf")
    List<Location> findAllLocations();

    @Query(value = "select m1 from MediaFile m1 " +
            "left join m1.mediaViews mv " +
            "left join mv.mediaUser mu on mu.userId = :userId " +
            "where m1.mediaFileId = :mediaFileId ")
    Optional<MediaFile> findByIdWithViews(@Param("mediaFileId") String mediaFileId, @Param("userId") String userId);

    @Query("SELECT mf FROM MediaFile mf " +
           "JOIN mf.media m " +
           "WHERE mf.streamable = true " +
           "AND m.imdbId IS NOT NULL " +
           "AND NOT EXISTS (SELECT 1 FROM MediaSubtitle ms WHERE ms.mediaFile = mf AND ms.languageCode = 'en') " +
           "AND NOT EXISTS (SELECT 1 FROM SubtitleJob sj WHERE sj.mediaFile = mf AND sj.status IN ('QUEUED', 'RUNNING'))")
    List<MediaFile> findMediaFilesNeedingSubtitles();

    @Query("SELECT mf FROM MediaFile mf " +
           "JOIN FETCH mf.media m " +
           "WHERE mf.streamable = true " +
           "AND m.imdbId IS NULL " +
           "ORDER BY mf.created DESC")
    List<MediaFile> findStreamableMediaFilesMissingImdbId(Pageable pageable);

    /** Every movie and series that can be compared to others. */
    @Query("SELECT mf FROM MediaFile mf " +
           "JOIN FETCH mf.media m " +
           "WHERE mf.mediaFileType IN (com.github.rahmnathan.localmovie.data.MediaFileType.MOVIE, " +
           "                           com.github.rahmnathan.localmovie.data.MediaFileType.SERIES) " +
           "AND m.title IS NOT NULL " +
           "AND m.genre IS NOT NULL " +
           "ORDER BY mf.id ASC")
    List<MediaFile> findAllForRecommendation();

    @Query("SELECT mf FROM MediaFile mf " +
           "JOIN FETCH mf.media m " +
           "WHERE mf.mediaFileType = com.github.rahmnathan.localmovie.data.MediaFileType.EPISODE " +
           "AND mf.parent.id = :seasonId " +
           "AND m.number > :number " +
           "ORDER BY m.number, mf.fileName")
    List<MediaFile> findEpisodesAfter(@Param("seasonId") Long seasonId, @Param("number") int number, Limit limit);

    @Query("SELECT mf FROM MediaFile mf " +
           "JOIN FETCH mf.media m " +
           "WHERE mf.mediaFileType = com.github.rahmnathan.localmovie.data.MediaFileType.EPISODE " +
           "AND mf.parent.parent.id = :seriesId " +
           "AND mf.parent.media.number = :season " +
           "AND m.number IS NOT NULL " +
           "ORDER BY m.number, mf.fileName")
    List<MediaFile> findEpisodesOfSeason(@Param("seriesId") Long seriesId, @Param("season") int season, Limit limit);
}
