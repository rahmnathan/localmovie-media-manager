package com.github.rahmnathan.localmovie.media.omdb;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class OmdbResponse {
    private static final Pattern RUNTIME_HOURS = Pattern.compile("(\\d+)\\s*h");
    private static final Pattern RUNTIME_MINUTES = Pattern.compile("(\\d+)\\s*min");

    @JsonProperty("Title")
    private String title;

    @JsonProperty("Year")
    private String year;

    @JsonProperty("imdbRating")
    private String imdbRating;

    @JsonProperty("Metascore")
    private String metascore;

    @JsonProperty("Genre")
    private String genre;

    @JsonProperty("Plot")
    private String plot;

    @JsonProperty("Runtime")
    private String runtime;

    @JsonProperty("Actors")
    private String actors;

    /** Comma-separated English names, original language first, e.g. "Spanish, English". */
    @JsonProperty("Language")
    private String language;

    @JsonProperty("Poster")
    private String poster;

    @JsonProperty("Type")
    private String type;

    @JsonProperty("imdbID")
    private String imdbId;

    @JsonProperty("Response")
    private String response;

    /** Set when Response is "False", e.g. "Incorrect IMDb ID." or "Request limit reached!". */
    @JsonProperty("Error")
    private String error;

    public boolean isSuccess() {
        return "True".equalsIgnoreCase(response);
    }

    /**
     * OMDb gives runtime as text like "148 min" (sometimes "N/A", or "1 h 30 min" in old records).
     * Returns whole minutes, or 0 when OMDb has no usable runtime.
     */
    @JsonIgnore
    public int getRuntimeMinutes() {
        if (runtime == null) {
            return 0;
        }
        Matcher hours = RUNTIME_HOURS.matcher(runtime);
        Matcher minutes = RUNTIME_MINUTES.matcher(runtime);
        int total = 0;
        if (hours.find()) {
            total += Integer.parseInt(hours.group(1)) * 60;
        }
        if (minutes.find()) {
            total += Integer.parseInt(minutes.group(1));
        }
        return total;
    }

    public boolean hasPoster() {
        return poster != null && !poster.equalsIgnoreCase("N/A") && !poster.isBlank();
    }
}
