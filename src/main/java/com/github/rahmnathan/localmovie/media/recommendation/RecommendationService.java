package com.github.rahmnathan.localmovie.media.recommendation;

import com.github.rahmnathan.localmovie.media.recommendation.ollama.OllamaClient;
import com.github.rahmnathan.localmovie.persistence.EpisodeService;
import com.github.rahmnathan.localmovie.persistence.entity.*;
import com.github.rahmnathan.localmovie.persistence.repository.MediaFileRepository;
import com.github.rahmnathan.localmovie.persistence.repository.MediaRecommendationRepository;
import com.github.rahmnathan.localmovie.persistence.repository.MediaUserRepository;
import com.github.rahmnathan.localmovie.persistence.repository.MediaViewRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class RecommendationService {
    private static final int MAX_RECOMMENDATIONS = 10;
    private static final int MIN_ACCEPTABLE_RECOMMENDATIONS = 4;
    private static final int MAX_HISTORY_FOR_PROMPT = 12;
    private static final int MAX_REASON_LENGTH = 180;

    private final OllamaClient ollamaClient;
    private final MediaUserRepository userRepository;
    private final MediaViewRepository viewRepository;
    private final MediaFileRepository fileRepository;
    private final MediaRecommendationRepository recommendationRepository;
    private final CandidateSelector candidateSelector;
    private final RecommendationPromptBuilder promptBuilder;
    private final RecommendationResponseParser responseParser;

    @Transactional
    public GenerationReport generateRecommendationsForUser(String userId) {
        log.info("Generating recommendations for user: {}", userId);

        if (!ollamaClient.isAvailable()) {
            log.warn("Ollama is not available, skipping recommendation generation");
            return GenerationReport.skipped(userId, "ollama_unavailable");
        }

        Optional<MediaUser> userOpt = userRepository.findByUserId(userId);
        if (userOpt.isEmpty()) {
            log.warn("User {} not found, skipping recommendations", userId);
            return GenerationReport.skipped(userId, "user_not_found");
        }

        MediaUser user = userOpt.get();
        int existingCount = recommendationRepository.findByMediaUserUserIdOrderByRankAsc(userId).size();

        // Get user's watch history (movies/series they've watched)
        List<MediaFile> watchedTitles = isActive(userId) ? getWatchedTitles(userId) : List.of();
        if (watchedTitles.isEmpty()) {
            log.info("No watch history for user {}, skipping recommendations", userId);
            return GenerationReport.skipped(userId, "no_watch_history");
        }

        List<MediaFile> watchHistory = watchedTitles.stream().limit(MAX_HISTORY_FOR_PROMPT).toList();

        // Get IDs of watched content to exclude
        Set<String> watchedIds = watchedTitles.stream()
                .map(MediaFile::getMediaFileId)
                .collect(Collectors.toSet());

        // Get candidate movies/series for recommendation (unwatched)
        List<MediaFile> candidates = candidateSelector.select(fileRepository.findAllForRecommendation(), watchedTitles, watchedIds);
        if (candidates.isEmpty()) {
            log.info("No unwatched candidates for user {}", userId);
            return GenerationReport.skipped(userId, "no_candidates");
        }

        // Build prompt and get recommendations from Ollama
        String prompt = promptBuilder.buildPrompt(watchHistory, candidates);
        int promptTokens = promptBuilder.estimateTokens(prompt);
        log.info("Ollama prompt prepared: chars={}, estimatedTokens={}, historyItems={}, candidates={}",
                prompt.length(), promptTokens, watchHistory.size(), candidates.size());
        String response = ollamaClient.generate(prompt);

        RecommendationSource source = RecommendationSource.OLLAMA;
        List<RecommendationResult> results = response == null || response.isBlank()
                ? List.of()
                : toRecommendationResults(responseParser.parseResponse(response, candidates, MAX_RECOMMENDATIONS));
        int parsedCount = results.size();
        int responseLength = response == null ? 0 : response.length();

        if (isLowQuality(results, candidates.size())) {
            log.info("Ollama recommendations were low quality (count={}), falling back to heuristic ranking for user {}",
                    results.size(), userId);
            results = buildFallbackRecommendations(watchHistory, candidates);
            source = RecommendationSource.HEURISTIC_FALLBACK;
        }

        results = deduplicateAndRank(results);
        boolean finalLowQuality = isLowQuality(results, candidates.size());

        if (results.isEmpty()) {
            if (existingCount > 0) {
                log.warn("No valid recommendations generated for user {}. Keeping {} existing recommendations.", userId, existingCount);
                return logAndReturn(GenerationReport.fromExisting(
                        userId, source, parsedCount, 0, existingCount, watchHistory.size(), candidates.size(), promptTokens, responseLength, true));
            }
            log.warn("No valid recommendations generated for user {} and no existing recommendations available.", userId);
            return logAndReturn(GenerationReport.generated(
                    userId, source, parsedCount, 0, existingCount, watchHistory.size(), candidates.size(), promptTokens, responseLength, false, true));
        }

        if (finalLowQuality && existingCount > 0) {
            log.warn("Generated recommendations still low quality for user {} (newCount={}, existingCount={}), keeping existing.",
                    userId, results.size(), existingCount);
            return logAndReturn(GenerationReport.fromExisting(
                    userId, source, parsedCount, results.size(), existingCount, watchHistory.size(), candidates.size(), promptTokens, responseLength, true));
        }

        saveRecommendations(user, results);

        log.info("Generated {} recommendations for user {}", results.size(), userId);
        return logAndReturn(GenerationReport.generated(
                userId, source, parsedCount, results.size(), existingCount, watchHistory.size(), candidates.size(), promptTokens, responseLength, true, finalLowQuality));
    }

    private GenerationReport logAndReturn(GenerationReport report) {
        log.info("Recommendation generation report: userId={} source={} reason={} persisted={} usedExisting={} " +
                        "parsed={} final={} existing={} history={} candidates={} promptTokens={} responseLength={} lowQuality={}",
                report.userId(),
                report.source(),
                report.reason(),
                report.persisted(),
                report.usedExisting(),
                report.parsedCount(),
                report.finalCount(),
                report.existingCount(),
                report.historyCount(),
                report.candidateCount(),
                report.promptTokens(),
                report.responseLength(),
                report.lowQuality());
        return report;
    }

    /** Everything the user ever watched for more than a moment, most recent first, with episodes counted as their series. */
    private List<MediaFile> getWatchedTitles(String userId) {
        return viewRepository.findRecentByUserIdWithMedia(userId, LocalDateTime.of(2000, 1, 1, 0, 0)).stream()
                .filter(view -> !view.isBarelyStarted())
                .map(MediaView::getMediaFile)
                .map(mediaFile -> EpisodeService.getSeries(mediaFile).orElse(mediaFile))
                .filter(mediaFile -> mediaFile.getMedia() != null)
                .distinct()
                .toList();
    }

    private boolean isActive(String userId) {
        return !viewRepository.findRecentByUserIdWithMedia(userId, LocalDateTime.now().minusMonths(6)).isEmpty();
    }

    private List<RecommendationResult> toRecommendationResults(List<RecommendationResponseParser.ParsedRecommendation> parsed) {
        if (parsed == null || parsed.isEmpty()) {
            return List.of();
        }
        return parsed.stream()
                .map(item -> new RecommendationResult(
                        item.mediaFile(),
                        sanitizeReason(item.reason(), item.mediaFile()),
                        0))
                .toList();
    }

    private List<RecommendationResult> deduplicateAndRank(List<RecommendationResult> rawResults) {
        if (rawResults.isEmpty()) {
            return List.of();
        }

        LinkedHashMap<String, RecommendationResult> unique = new LinkedHashMap<>();
        for (RecommendationResult result : rawResults) {
            String mediaFileId = result.mediaFile().getMediaFileId();
            unique.putIfAbsent(mediaFileId, result);
            if (unique.size() >= MAX_RECOMMENDATIONS) {
                break;
            }
        }

        List<RecommendationResult> ranked = new ArrayList<>();
        int rank = 1;
        for (RecommendationResult result : unique.values()) {
            ranked.add(new RecommendationResult(result.mediaFile(), result.reason(), rank++));
        }
        return ranked;
    }

    private String sanitizeReason(String reason, MediaFile mediaFile) {
        String cleaned = reason == null ? "" : reason.replaceAll("\\s+", " ").trim();
        if (cleaned.isBlank()) {
            return buildDefaultReason(mediaFile);
        }
        if (cleaned.length() > MAX_REASON_LENGTH) {
            return cleaned.substring(0, MAX_REASON_LENGTH - 3) + "...";
        }
        if (cleaned.length() < 12) {
            return buildDefaultReason(mediaFile);
        }
        return cleaned;
    }

    private String buildDefaultReason(MediaFile mediaFile) {
        if (mediaFile == null || mediaFile.getMedia() == null) {
            return "Recommended based on your recent watch history.";
        }

        List<String> genres = promptBuilder.splitGenres(mediaFile.getMedia().getGenre());
        if (genres.isEmpty()) {
            return "Recommended based on your recent watch history.";
        }

        return "Matches your interest in " + String.join(", ", genres.stream().limit(2).toList()) + ".";
    }

    /** The candidates come sorted by how well they match. */
    private List<RecommendationResult> buildFallbackRecommendations(List<MediaFile> watchHistory, List<MediaFile> candidates) {
        Set<String> preferredGenres = promptBuilder.extractTopGenres(watchHistory, 8).stream()
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());

        List<RecommendationResult> results = new ArrayList<>();
        for (MediaFile candidate : candidates.stream().limit(MAX_RECOMMENDATIONS).toList()) {
            List<String> matchedGenres = promptBuilder.splitGenres(candidate.getMedia().getGenre()).stream()
                    .filter(preferredGenres::contains)
                    .limit(2)
                    .toList();
            String reason = matchedGenres.isEmpty()
                    ? "Strong unwatched pick aligned with your recent viewing."
                    : "Because you often watch " + String.join(", ", matchedGenres) + ".";
            results.add(new RecommendationResult(candidate, sanitizeReason(reason, candidate), results.size() + 1));
        }

        return results;
    }

    private boolean isLowQuality(List<RecommendationResult> results, int candidateCount) {
        if (results.isEmpty()) {
            return true;
        }

        int minimumExpected = Math.min(MIN_ACCEPTABLE_RECOMMENDATIONS, candidateCount);
        if (results.size() < minimumExpected) {
            return true;
        }

        long distinctReasons = results.stream().map(RecommendationResult::reason).distinct().count();
        return distinctReasons <= 1;
    }

    @Transactional
    protected void saveRecommendations(MediaUser user, List<RecommendationResult> results) {
        List<RecommendationResult> dedupedResults = deduplicateAndRank(results);

        // Clear existing recommendations for this user
        recommendationRepository.deleteByMediaUserUserId(user.getUserId());
        recommendationRepository.flush();

        // Save new recommendations
        for (RecommendationResult result : dedupedResults) {
            MediaRecommendation recommendation = new MediaRecommendation(
                    result.mediaFile(),
                    user,
                    result.reason(),
                    result.rank()
            );
            recommendationRepository.save(recommendation);
        }
    }

    public List<MediaRecommendation> getRecommendationsForUser(String userId) {
        return recommendationRepository.findByMediaUserUserIdOrderByRankAsc(userId);
    }

    public boolean hasRecommendations(String userId) {
        return recommendationRepository.existsByMediaUserUserId(userId);
    }

    public enum RecommendationSource {
        OLLAMA,
        HEURISTIC_FALLBACK,
        EXISTING_STALE,
        SKIPPED
    }

    public record GenerationReport(
            String userId,
            RecommendationSource source,
            String reason,
            int parsedCount,
            int finalCount,
            int existingCount,
            int historyCount,
            int candidateCount,
            int promptTokens,
            int responseLength,
            boolean persisted,
            boolean usedExisting,
            boolean lowQuality
    ) {
        static GenerationReport skipped(String userId, String reason) {
            return new GenerationReport(userId, RecommendationSource.SKIPPED, reason,
                    0, 0, 0, 0, 0, 0, 0, false, false, false);
        }

        static GenerationReport generated(String userId,
                                          RecommendationSource source,
                                          int parsedCount,
                                          int finalCount,
                                          int existingCount,
                                          int historyCount,
                                          int candidateCount,
                                          int promptTokens,
                                          int responseLength,
                                          boolean persisted,
                                          boolean lowQuality) {
            return new GenerationReport(userId, source, "generated",
                    parsedCount, finalCount, existingCount, historyCount, candidateCount,
                    promptTokens, responseLength, persisted, false, lowQuality);
        }

        static GenerationReport fromExisting(String userId,
                                             RecommendationSource sourceBeforeFallback,
                                             int parsedCount,
                                             int finalCount,
                                             int existingCount,
                                             int historyCount,
                                             int candidateCount,
                                             int promptTokens,
                                             int responseLength,
                                             boolean lowQuality) {
            return new GenerationReport(userId, RecommendationSource.EXISTING_STALE, "kept_existing_after_" + sourceBeforeFallback.name().toLowerCase(Locale.ROOT),
                    parsedCount, finalCount, existingCount, historyCount, candidateCount,
                    promptTokens, responseLength, false, true, lowQuality);
        }
    }

    private record RecommendationResult(MediaFile mediaFile, String reason, int rank) {}
}
