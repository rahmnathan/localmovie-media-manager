package com.github.rahmnathan.localmovie.persistence.repository;

import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFileEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface MediaFileEventRepository extends JpaRepository<MediaFileEvent, Long> {
    void deleteAllByRelativePath(String path);
    void deleteAllByRelativePathStartingWith(String pathPrefix);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE MediaFileEvent e SET e.relativePath = :relativePath WHERE e.mediaFile = :mediaFile")
    void updateRelativePath(@Param("mediaFile") MediaFile mediaFile, @Param("relativePath") String relativePath);

    List<MediaFileEvent> findAllByTimestampAfterOrderByTimestampAsc(LocalDateTime localDateTime, Pageable pageable);
    long countAllByTimestampAfter(LocalDateTime localDateTime);
}
