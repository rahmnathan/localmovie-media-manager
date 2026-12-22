package com.github.rahmnathan.localmovie.media.recommendation;

import com.github.rahmnathan.localmovie.persistence.entity.Media;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CandidateSelectorTest {
    private final CandidateSelector selector = new CandidateSelector();
    private long nextId = 1;

    @Test
    void ranksSimilarTitlesFirstAndLeavesOutWatchedOnes() {
        MediaFile watched = title("Alien", "Horror, Sci-Fi", "Sigourney Weaver", "8.5", "1979");
        MediaFile watchedComedy = title("Airplane!", "Comedy", "Leslie Nielsen", "7.7", "1980");
        MediaFile similar = title("Aliens", "Horror, Sci-Fi", "Sigourney Weaver, Michael Biehn", "7.5", "1986");
        MediaFile unrelated = title("Pride and Prejudice", "Romance, Drama", "Keira Knightley", "7.5", "1986");

        List<MediaFile> result = selector.select(List.of(unrelated, watched, similar, watchedComedy),
                List.of(watchedComedy, watched), Set.of(watched.getMediaFileId(), watchedComedy.getMediaFileId()));

        assertThat(result).containsExactly(similar, unrelated);
    }

    @Test
    void considersTheWholeLibraryAndLimitsTheShortlist() {
        MediaFile watched = title("Watched", "Western", null, "8.0", "1990");
        List<MediaFile> library = new ArrayList<>(List.of(watched));
        for (int i = 0; i < 500; i++) {
            library.add(title("Filler " + i, "Drama", null, "6.0", "1990"));
        }
        MediaFile best = title("Last in the library", "Western", null, "8.0", "1990");
        library.add(best);

        List<MediaFile> result = selector.select(library, List.of(watched), Set.of(watched.getMediaFileId()));

        assertThat(result).hasSize(CandidateSelector.SHORTLIST_SIZE).doesNotHaveDuplicates().first().isEqualTo(best);
    }

    @Test
    void copesWithMissingData() {
        MediaFile bare = title("Bare", "N/A", null, "N/A", null);
        MediaFile series = title("Series", "Drama", "N/A", null, "2015-");

        assertThat(selector.select(List.of(bare, series), List.of(title("Home video", null, null, null, "?")), Set.of()))
                .containsExactlyInAnyOrder(bare, series);
    }

    private MediaFile title(String title, String genre, String actors, String rating, String year) {
        Media media = Media.builder().title(title).genre(genre).actors(actors).imdbRating(rating).releaseYear(year).build();
        return MediaFile.builder().id(nextId).mediaFileId("id-" + nextId++).media(media).build();
    }
}
