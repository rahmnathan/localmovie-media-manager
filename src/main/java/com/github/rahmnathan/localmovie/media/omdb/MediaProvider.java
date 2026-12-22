package com.github.rahmnathan.localmovie.media.omdb;

import com.fasterxml.jackson.core.JacksonException;
import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.github.rahmnathan.localmovie.persistence.entity.Media;
import com.github.rahmnathan.localmovie.persistence.entity.MediaImage;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.client.jaxrs.ResteasyWebTarget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.Closeable;
import java.util.Locale;
import java.util.Optional;

@Component
public class MediaProvider implements Closeable {
    private static final Logger logger = LoggerFactory.getLogger(MediaProvider.class);
    private static final String OMDB_URL = "https://www.omdbapi.com";

    private final Client client;
    private final OmdbApi omdbApi;
    private final ServiceConfig serviceConfig;

    @Autowired
    public MediaProvider(ServiceConfig serviceConfig) {
        this(serviceConfig, OMDB_URL);
    }

    // Package-private: tests point this at a local server.
    MediaProvider(ServiceConfig serviceConfig, String omdbUrl) {
        this.serviceConfig = serviceConfig;
        this.client = ClientBuilder.newBuilder().build();

        ResteasyWebTarget target = (ResteasyWebTarget) client.target(omdbUrl);
        this.omdbApi = target.proxy(OmdbApi.class);
    }

    public Media getMovie(String title, String year) throws MediaProviderException {
        logger.debug("Request for movie: {}", title);

        OmdbResponse response = omdbApi.getMedia(title, year, "movie", serviceConfig.getOmdb().getApiKey());

        Media media = buildMedia(response, title, null, MediaType.MOVIE);
        logger.debug("Movie response: {}", media);
        return media;
    }

    public Media getSeries(String title, String year) throws MediaProviderException {
        logger.debug("Received request for series: {}", title);

        OmdbResponse response = omdbApi.getMedia(title, year, "series", serviceConfig.getOmdb().getApiKey());

        Media media = buildMedia(response, title, null, MediaType.SERIES);
        logger.debug("Series response: {}", media);
        return media;
    }

    /**
     * Looks media up by IMDb ID instead of title, for correcting a wrong title match.
     * The title is kept as given (movies are titled from their file name, like the title lookup does).
     */
    public Media getByImdbId(String imdbId, MediaType mediaType, String title) throws MediaProviderException {
        logger.debug("Request for {} by IMDb ID: {}", mediaType, imdbId);

        OmdbResponse response = omdbApi.getMediaById(imdbId, serviceConfig.getOmdb().getApiKey());
        if (response != null && response.isSuccess() && response.getType() != null
                && !response.getType().equalsIgnoreCase(mediaType.name())) {
            throw new MediaTypeMismatchException("IMDb ID " + imdbId + " is a " + response.getType() + ", not a " + mediaType);
        }

        return buildMedia(response, title, null, mediaType);
    }

    public Media getEpisode(String seriesTitle, Integer seasonNumber, Integer episodeNumber) throws MediaProviderException {
        logger.debug("Received request for episode. Series: {} season number: {} episode number: {}", seriesTitle, seasonNumber, episodeNumber);

        OmdbResponse response = omdbApi.getEpisode(seriesTitle, seasonNumber, episodeNumber, "episode", serviceConfig.getOmdb().getApiKey());

        Media media = buildMedia(response, seriesTitle, episodeNumber, MediaType.EPISODE);
        logger.debug("Episode response: {}", media);
        return media;
    }

    /**
     * Runtime only, by IMDb ID (no poster download), for back-filling media stored before runtime was saved.
     * Returns 0 when OMDb has no runtime for it.
     */
    public int getRuntimeMinutes(String imdbId) throws MediaProviderException {
        OmdbResponse response;
        try {
            response = omdbApi.getMediaById(imdbId, serviceConfig.getOmdb().getApiKey());
        } catch (ProcessingException e) {
            // OMDb sometimes returns invalid JSON for one record (e.g. tt21601996: a plot with a badly escaped HTML link).
            // That is permanent for the record, so treat it as "no runtime" rather than an outage that blocks the queue.
            if (hasCause(e, JacksonException.class)) {
                throw new MediaNotFoundException("OMDb returned unreadable JSON for " + imdbId + ": " + e.getMessage());
            }
            throw e;
        }
        if (response == null) {
            throw new MediaProviderException("No response from OMDb for " + imdbId);
        }
        if (!response.isSuccess()) {
            String error = response.getError() == null ? "" : response.getError();
            // Only a definite "no such ID" counts as not found; limits and outages must not be stored as "no runtime".
            if (error.toLowerCase().contains("incorrect imdb id") || error.toLowerCase().contains("not found")) {
                throw new MediaNotFoundException("OMDb has no " + imdbId + ": " + error);
            }
            throw new MediaProviderException("OMDb lookup failed for " + imdbId + ": " + error);
        }
        return response.getRuntimeMinutes();
    }

    /**
     * Original language of a movie or series as an English name (e.g. "Spanish"), used to pick the audio track.
     * Empty when unknown: a failed lookup must never stop a conversion.
     */
    public Optional<String> getOriginalLanguage(String title, String year, MediaType mediaType) {
        try {
            OmdbResponse response = omdbApi.getMedia(title, year, mediaType.name().toLowerCase(Locale.ROOT), serviceConfig.getOmdb().getApiKey());
            if (response == null || !response.isSuccess() || response.getLanguage() == null) {
                return Optional.empty();
            }
            String language = response.getLanguage().split(",")[0].trim();
            return language.isEmpty() || language.equalsIgnoreCase("N/A") || language.equalsIgnoreCase("None")
                    ? Optional.empty() : Optional.of(language);
        } catch (RuntimeException e) {
            logger.warn("Could not look up the original language of {}: {}", title, e.getMessage());
            return Optional.empty();
        }
    }

    private static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    private Media buildMedia(OmdbResponse response, String requestedTitle, Integer number, MediaType mediaType) throws MediaProviderException {
        if (response == null || !response.isSuccess()) {
            throw new MediaNotFoundException("Media not found.");
        }

        Media.MediaBuilder mediaBuilder = Media.builder()
                .mediaType(mediaType)
                .imdbRating(response.getImdbRating())
                .metaRating(response.getMetascore())
                .releaseYear(response.getYear())
                .genre(response.getGenre())
                .plot(response.getPlot())
                .actors(response.getActors())
                .runtimeMinutes(response.getRuntimeMinutes())
                .imdbId(response.getImdbId());

        if (mediaType == MediaType.EPISODE || mediaType == MediaType.SERIES) {
            mediaBuilder.number(number);
            if (response.getTitle() != null && !response.getTitle().isBlank()) {
                mediaBuilder.title(response.getTitle());
            } else if (MediaType.EPISODE == mediaType) {
                mediaBuilder.title("Episode " + number);
            } else {
                mediaBuilder.title("Season " + number);
            }
        } else {
            mediaBuilder.title(requestedTitle);
        }

        Media result = mediaBuilder.build();

        if (response.hasPoster()) {
            byte[] posterData = fetchPoster(response.getPoster());
            if (posterData != null) {
                MediaImage mediaImage = new MediaImage(posterData, result);
                result.setImage(mediaImage);
            }
        }

        return result;
    }

    private byte[] fetchPoster(String posterUrl) {
        try {
            Response response = client.target(posterUrl)
                    .request()
                    .get();

            if (response.getStatus() == 200) {
                return response.readEntity(byte[].class);
            } else {
                logger.warn("Failed to fetch poster from {}. Status: {}", posterUrl, response.getStatus());
                return null;
            }
        } catch (Exception e) {
            logger.warn("Failed to fetch poster from {}: {}", posterUrl, e.getMessage());
            return null;
        }
    }

    @Override
    public void close() {
        if (client != null) {
            client.close();
        }
    }
}
