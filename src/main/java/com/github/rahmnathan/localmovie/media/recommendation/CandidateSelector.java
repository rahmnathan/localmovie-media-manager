package com.github.rahmnathan.localmovie.media.recommendation;

import com.github.rahmnathan.localmovie.persistence.entity.Media;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import org.springframework.stereotype.Component;

import java.time.Year;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Narrows the library down to a shortlist for the language model, which can't read all of it.
 * <p>
 * The weights were tried out on real history (December 2026) by hiding each title someone had watched and checking
 * whether it made the shortlist: 29% did, random picks 5%. Nearly all of that comes from rating and recent releases.
 * Genres and actors made no measurable difference, but 60 titles from two people are too few to rule them out; they
 * are here to make the lists personal. Preferring similar release years made it worse.
 */
@Component
public class CandidateSelector {
    static final int SHORTLIST_SIZE = 40;
    /** Picked at random from the runners-up, so the recommendations change now and then. */
    private static final int RANDOM_PICKS = 10;
    private static final int RUNNERS_UP = 100;

    private static final int CLOSEST_TITLES = 3;
    private static final double ACTOR_WEIGHT = 0.3;
    private static final double RATING_WEIGHT = 1.0;
    private static final double NEW_RELEASE_WEIGHT = 0.6;
    private static final int NEW_RELEASE_YEARS = 10;
    private static final double AVERAGE_RATING = 6.0;

    /** @return the best matches first, followed by the random picks */
    public List<MediaFile> select(List<MediaFile> library, List<MediaFile> watched, Set<String> excludedIds) {
        Map<String, Double> genreWeights = weighGenres(library);
        List<Traits> watchedTraits = watched.stream().map(MediaFile::getMedia).map(Traits::of).toList();

        Map<MediaFile, Double> scores = new HashMap<>();
        for (MediaFile candidate : library) {
            if (!excludedIds.contains(candidate.getMediaFileId())) {
                scores.put(candidate, score(candidate.getMedia(), watchedTraits, genreWeights));
            }
        }
        List<MediaFile> ranked = scores.entrySet().stream()
                .sorted(Map.Entry.<MediaFile, Double>comparingByValue().reversed()
                        .thenComparing(entry -> entry.getKey().getMediaFileId()))
                .map(Map.Entry::getKey)
                .toList();

        int best = Math.min(SHORTLIST_SIZE - RANDOM_PICKS, ranked.size());
        List<MediaFile> shortlist = new ArrayList<>(ranked.subList(0, best));
        List<MediaFile> runnersUp = new ArrayList<>(ranked.subList(best, Math.min(best + RUNNERS_UP, ranked.size())));
        Collections.shuffle(runnersUp);
        shortlist.addAll(runnersUp.subList(0, Math.min(RANDOM_PICKS, runnersUp.size())));
        return shortlist;
    }

    private static double score(Media media, List<Traits> watched, Map<String, Double> genreWeights) {
        Traits traits = Traits.of(media);
        // Only the closest titles: someone who likes both horror and cartoons doesn't want the average of the two
        double similarity = watched.stream()
                .map(other -> genreSimilarity(traits.genres(), other.genres(), genreWeights)
                        + ACTOR_WEIGHT * Math.min(2, countCommon(traits.actors(), other.actors())))
                .sorted(Comparator.reverseOrder())
                .limit(CLOSEST_TITLES)
                .mapToDouble(Double::doubleValue)
                .sum() / CLOSEST_TITLES;

        double rating = (parse(media.getImdbRating(), AVERAGE_RATING) - AVERAGE_RATING) / 4;
        double age = Year.now().getValue() - parse(firstYear(media.getReleaseYear()), 0);
        double newness = Math.clamp(1 - age / NEW_RELEASE_YEARS, 0, 1);
        return similarity + RATING_WEIGHT * rating + NEW_RELEASE_WEIGHT * newness;
    }

    /** Sharing a rare genre says more than sharing "drama". */
    private static Map<String, Double> weighGenres(List<MediaFile> library) {
        return library.stream()
                .flatMap(mediaFile -> split(mediaFile.getMedia().getGenre()).stream())
                .collect(Collectors.groupingBy(genre -> genre, Collectors.counting()))
                .entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> Math.pow(Math.log((double) library.size() / entry.getValue()), 2)));
    }

    /** 0 = nothing in common, 1 = same genres. */
    private static double genreSimilarity(Set<String> first, Set<String> second, Map<String, Double> weights) {
        Set<String> common = new HashSet<>(first);
        common.retainAll(second);
        double total = Math.sqrt(sum(first, weights) * sum(second, weights));
        return total == 0 ? 0 : sum(common, weights) / total;
    }

    private static double sum(Collection<String> genres, Map<String, Double> weights) {
        return genres.stream().mapToDouble(genre -> weights.getOrDefault(genre, 0.0)).sum();
    }

    private static long countCommon(Set<String> first, Set<String> second) {
        return first.stream().filter(second::contains).count();
    }

    private static Set<String> split(String values) {
        return values == null ? Set.of() : Arrays.stream(values.split(","))
                .map(value -> value.trim().toLowerCase())
                .filter(value -> !value.isEmpty() && !value.equals("n/a"))
                .collect(Collectors.toSet());
    }

    /** Series have a range, e.g. "2015-2022". */
    private static String firstYear(String releaseYear) {
        return releaseYear == null || releaseYear.length() < 4 ? null : releaseYear.substring(0, 4);
    }

    private static double parse(String value, double fallback) {
        try {
            return value == null ? fallback : Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private record Traits(Set<String> genres, Set<String> actors) {
        static Traits of(Media media) {
            return new Traits(split(media.getGenre()), split(media.getActors()));
        }
    }
}
