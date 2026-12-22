package com.github.rahmnathan.localmovie.persistence;

import com.github.rahmnathan.localmovie.data.MediaRequest;
import com.github.rahmnathan.localmovie.geo.GeoLocationService;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import com.github.rahmnathan.localmovie.persistence.entity.MediaUser;
import com.github.rahmnathan.localmovie.persistence.entity.MediaView;
import com.github.rahmnathan.localmovie.persistence.repository.MediaFileRepository;
import com.github.rahmnathan.localmovie.persistence.repository.MediaUserRepository;
import com.github.rahmnathan.localmovie.persistence.repository.MediaViewRepository;
import com.github.rahmnathan.localmovie.web.filter.ClientInfoProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MediaViewService {
    private static final double MILLISECONDS_TO_SECONDS = 1000.0;
    private static final double ASSUME_MILLISECONDS_THRESHOLD = 100_000.0;
    private static final int MAX_USER_AGENT_LENGTH = 512;

    private final MediaFileRepository fileRepository;
    private final MediaViewRepository mediaViewRepository;
    private final MediaUserRepository userRepository;
    private final SecurityUtils securityUtils;
    private final ClientInfoProvider clientInfoProvider;
    private final GeoLocationService geoLocationService;
    private final EpisodeService episodeService;

    @Transactional
    public void addView(String id, Double position, Double duration) {
        addView(id, securityUtils.getUsername(), position, duration);
    }

    @Transactional
    public void addView(String id, String userId, Double position, Double duration) {
        Optional<MediaFile> mediaFileOptional = fileRepository.findByMediaFileId(id);
        if (mediaFileOptional.isEmpty()) return;

        MediaFile mediaFile = mediaFileOptional.get();
        String userName = userId != null ? userId : securityUtils.getUsername();
        Double normalizedPosition = normalizeToSeconds(position);
        Double normalizedDuration = normalizeToSeconds(duration);
        log.info("Adding view for User: {} Path: {} Position: {} Duration: {}", userName, mediaFile.getPath(), normalizedPosition, normalizedDuration);

        // Find existing view for this user
        Optional<MediaView> existingView = mediaFile.getMediaViews().stream()
                .filter(v -> v.getMediaUser().getUserId().equals(userName))
                .findFirst();

        if (existingView.isEmpty()) {
            MediaUser mediaUser = userRepository.findByUserId(userName).orElse(new MediaUser(userName));
            MediaView mediaView = new MediaView(mediaFile, mediaUser, normalizedPosition, normalizedDuration);
            updateClientLocation(mediaView);
            mediaFile.addMediaView(mediaView);
            mediaUser.addMediaView(mediaView);
            userRepository.save(mediaUser);
            mediaViewRepository.save(mediaView);
        } else {
            MediaView mediaView = existingView.get();
            mediaView.setPosition(normalizedPosition);
            mediaView.setHidden(false);
            if (normalizedDuration != null && normalizedDuration > 0) {
                mediaView.setDuration(normalizedDuration);
            }
            updateClientLocation(mediaView);
        }

        fileRepository.save(mediaFile);
    }

    /**
     * Records where the current request comes from (client IP, user agent, approximate location).
     * Kept as the latest value only; the location is looked up again when the IP changes or when no
     * location was found before (e.g. the GeoIP database wasn't available yet).
     */
    void updateClientLocation(MediaView mediaView) {
        clientInfoProvider.current().ifPresent(client -> {
            if (StringUtils.isNotBlank(client.userAgent())) {
                mediaView.setUserAgent(StringUtils.truncate(client.userAgent(), MAX_USER_AGENT_LENGTH));
            }
            if (StringUtils.isBlank(client.ip())) {
                return;
            }
            boolean ipChanged = !client.ip().equals(mediaView.getClientIp());
            boolean noLocation = mediaView.getCountry() == null;
            if (!ipChanged && !noLocation) {
                return;
            }
            mediaView.setClientIp(client.ip());
            geoLocationService.lookup(client.ip()).ifPresentOrElse(location -> {
                mediaView.setCity(location.city());
                mediaView.setRegion(location.region());
                mediaView.setCountry(location.country());
                mediaView.setLatitude(location.latitude());
                mediaView.setLongitude(location.longitude());
            }, () -> {
                if (ipChanged) {
                    mediaView.setCity(null);
                    mediaView.setRegion(null);
                    mediaView.setCountry(null);
                    mediaView.setLatitude(null);
                    mediaView.setLongitude(null);
                }
            });
        });
    }

    public long countHistory() {
        return getContinueWatching().size();
    }

    public List<MediaFile> getHistory(MediaRequest request) {
        return getContinueWatching().stream()
                .skip((long) request.getPage() * request.getPageSize())
                .limit(request.getPageSize())
                .toList();
    }

    /**
     * What the user would want to go on with, most recently watched first: movies that aren't finished, and for each
     * series the episode they stopped in, or the next one if they finished it.
     */
    private List<MediaFile> getContinueWatching() {
        List<MediaView> views = mediaViewRepository.findVisibleByUserId(securityUtils.getUsername(), LocalDateTime.now().minusMonths(3));
        Set<Long> handled = new HashSet<>();
        List<MediaFile> result = new ArrayList<>();
        for (MediaView view : views) {
            MediaFile mediaFile = view.getMediaFile();
            Long title = EpisodeService.getSeries(mediaFile).orElse(mediaFile).getId();
            if (!handled.add(title)) {
                continue;
            }
            if (view.isFinished()) {
                episodeService.findNextEpisode(mediaFile).ifPresent(result::add);
            } else {
                result.add(mediaFile);
            }
        }
        return result;
    }

    private Double normalizeToSeconds(Double value) {
        if (value == null || value <= 0) {
            return value;
        }
        if (value > ASSUME_MILLISECONDS_THRESHOLD) {
            return value / MILLISECONDS_TO_SECONDS;
        }
        return value;
    }

    @Transactional
    public void clearHistory() {
        String username = securityUtils.getUsername();
        log.info("Clearing history for user: {}", username);
        mediaViewRepository.deleteAllByUserId(username);
    }

    @Transactional
    public void removeFromHistory(String mediaFileId) {
        String username = securityUtils.getUsername();
        log.info("Removing {} from history for user: {}", mediaFileId, username);
        // For a series all of it has to go, or the previous episode would take its place
        fileRepository.findByMediaFileId(mediaFileId).flatMap(EpisodeService::getSeries).ifPresentOrElse(
                series -> mediaViewRepository.hideSeries(series.getId(), username),
                () -> mediaViewRepository.deleteByMediaFileIdAndUserId(mediaFileId, username));
    }
}
