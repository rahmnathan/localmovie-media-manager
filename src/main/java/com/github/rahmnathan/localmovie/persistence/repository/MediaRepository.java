package com.github.rahmnathan.localmovie.persistence.repository;

import com.github.rahmnathan.localmovie.persistence.entity.Media;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MediaRepository extends CrudRepository<Media, Long> {

    /** Media stored before runtime was saved (runtimeMinutes null) that OMDb can look up by IMDb ID. */
    List<Media> findByRuntimeMinutesIsNullAndImdbIdIsNotNullOrderByIdAsc(Pageable pageable);
}
