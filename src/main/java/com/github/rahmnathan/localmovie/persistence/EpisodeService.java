package com.github.rahmnathan.localmovie.persistence;

import com.github.rahmnathan.localmovie.data.MediaFileType;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import com.github.rahmnathan.localmovie.persistence.repository.MediaFileRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class EpisodeService {
    private final MediaFileRepository fileRepository;

    /**
     * The next episode of the season, or the first one of the next season. Goes by number instead of taking the next
     * file: an episode can be in the library twice (e.g. as .mkv and .mp4). Never skips a season that is missing.
     */
    public Optional<MediaFile> findNextEpisode(MediaFile episode) {
        MediaFile season = episode.getParent();
        if (episode.getMediaFileType() != MediaFileType.EPISODE || season == null
                || episode.getMedia() == null || episode.getMedia().getNumber() == null) {
            return Optional.empty();
        }

        List<MediaFile> next = fileRepository.findEpisodesAfter(season.getId(), episode.getMedia().getNumber(), Limit.of(1));
        if (next.isEmpty() && season.getParent() != null && season.getMedia() != null && season.getMedia().getNumber() != null) {
            next = fileRepository.findEpisodesOfSeason(season.getParent().getId(), season.getMedia().getNumber() + 1, Limit.of(1));
        }
        return next.stream().findFirst();
    }

    /** The series an episode belongs to; empty for anything else. */
    public static Optional<MediaFile> getSeries(MediaFile episode) {
        if (episode.getMediaFileType() != MediaFileType.EPISODE || episode.getParent() == null) {
            return Optional.empty();
        }
        MediaFile season = episode.getParent();
        return Optional.of(season.getParent() == null ? season : season.getParent());
    }
}
