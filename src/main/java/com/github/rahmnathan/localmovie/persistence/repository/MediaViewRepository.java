package com.github.rahmnathan.localmovie.persistence.repository;

import com.github.rahmnathan.localmovie.persistence.entity.MediaView;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public interface MediaViewRepository extends JpaRepository<MediaView, Long> {

    @Modifying
    @Query("DELETE FROM MediaView mv WHERE mv.mediaUser.userId = :userId")
    void deleteAllByUserId(@Param("userId") String userId);

    @Modifying
    @Query("DELETE FROM MediaView mv WHERE mv.mediaFile.mediaFileId = :mediaFileId AND mv.mediaUser.userId = :userId")
    void deleteByMediaFileIdAndUserId(@Param("mediaFileId") String mediaFileId, @Param("userId") String userId);

    @Query("SELECT mv FROM MediaView mv " +
           "JOIN FETCH mv.mediaFile mf " +
           "LEFT JOIN FETCH mf.media " +
           "WHERE mv.mediaUser.userId = :userId " +
           "AND mv.updated > :since " +
           "ORDER BY mv.updated DESC")
    List<MediaView> findRecentByUserIdWithMedia(@Param("userId") String userId, @Param("since") LocalDateTime since);

    @Query("SELECT mv FROM MediaView mv " +
           "JOIN FETCH mv.mediaFile mf " +
           "JOIN FETCH mv.mediaUser mu " +
           "WHERE mf.mediaFileId IN :mediaFileIds " +
           "AND mu.userId = :userId")
    List<MediaView> findByMediaFileIdsAndUserId(@Param("mediaFileIds") Collection<String> mediaFileIds,
                                                @Param("userId") String userId);

    /** Most recently watched first. */
    @Query("SELECT mv FROM MediaView mv " +
           "JOIN FETCH mv.mediaFile mf " +
           "LEFT JOIN FETCH mf.media " +
           "WHERE mv.mediaUser.userId = :userId " +
           "AND mv.updated > :since " +
           "AND mv.hidden = false " +
           "ORDER BY mv.updated DESC")
    List<MediaView> findVisibleByUserId(@Param("userId") String userId, @Param("since") LocalDateTime since);

    @Modifying
    @Query("UPDATE MediaView mv SET mv.hidden = true WHERE mv.mediaUser.userId = :userId AND mv.mediaFile.id IN (" +
           "SELECT mf.id FROM MediaFile mf LEFT JOIN mf.parent p LEFT JOIN p.parent pp WHERE p.id = :seriesId OR pp.id = :seriesId)")
    void hideSeries(@Param("seriesId") Long seriesId, @Param("userId") String userId);
}
