package com.github.rahmnathan.localmovie.media.omdb;

import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.persistence.entity.Media;
import com.github.rahmnathan.localmovie.persistence.repository.MediaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Fills in runtime for media saved before runtime was stored. New media get it from the normal OMDb lookup.
 * Works in small hourly batches to stay well inside the OMDb daily request limit
 * (default 25/hour = 600/day; ~2,700 existing titles take about 5 days).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RuntimeBackfillService {

    private final MediaRepository mediaRepository;
    private final MediaProvider mediaProvider;
    private final ServiceConfig serviceConfig;

    @Value("${service.omdb.runtimeBackfillBatchSize:25}")
    private int batchSize;

    @Scheduled(initialDelayString = "${service.omdb.runtimeBackfillInitialDelayMs:300000}",
               fixedDelayString = "${service.omdb.runtimeBackfillDelayMs:3600000}")
    @SchedulerLock(name = "runtime-backfill-lock", lockAtMostFor = "PT30M")
    @Transactional
    public void backfillRuntimes() {
        if (!serviceConfig.getOmdb().isEnabled() || batchSize <= 0) {
            return;
        }

        List<Media> batch = mediaRepository.findByRuntimeMinutesIsNullAndImdbIdIsNotNullOrderByIdAsc(PageRequest.of(0, batchSize));
        if (batch.isEmpty()) {
            return;
        }

        int filled = 0;
        for (Media media : batch) {
            try {
                media.setRuntimeMinutes(mediaProvider.getRuntimeMinutes(media.getImdbId()));
                filled++;
            } catch (MediaNotFoundException e) {
                log.info("No OMDb record for {} ({}); marking runtime unknown", media.getImdbId(), media.getTitle());
                media.setRuntimeMinutes(0);
            } catch (MediaProviderException | RuntimeException e) {
                // Likely the daily limit or an outage: stop and retry next run instead of burning more requests.
                log.warn("Runtime backfill stopped after {} of {}: {}", filled, batch.size(), e.getMessage());
                break;
            }
        }
        mediaRepository.saveAll(batch);
        log.info("Runtime backfill: filled {} of {} media", filled, batch.size());
    }
}
