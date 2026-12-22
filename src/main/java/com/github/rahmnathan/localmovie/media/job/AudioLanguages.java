package com.github.rahmnathan.localmovie.media.job;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Turns a language name from OMDb into the codes video files use to tag audio tracks. */
final class AudioLanguages {
    private static final List<String> ENGLISH = List.of("eng", "en");

    /** Languages with two ISO 639-2 codes; Matroska files use the older "bibliographic" one. */
    private static final Map<String, String> BIBLIOGRAPHIC_CODES = Map.ofEntries(
            Map.entry("sqi", "alb"), Map.entry("hye", "arm"), Map.entry("eus", "baq"), Map.entry("mya", "bur"),
            Map.entry("zho", "chi"), Map.entry("ces", "cze"), Map.entry("nld", "dut"), Map.entry("fra", "fre"),
            Map.entry("kat", "geo"), Map.entry("deu", "ger"), Map.entry("ell", "gre"), Map.entry("isl", "ice"),
            Map.entry("mkd", "mac"), Map.entry("msa", "may"), Map.entry("fas", "per"), Map.entry("ron", "rum"),
            Map.entry("slk", "slo"), Map.entry("bod", "tib"), Map.entry("cym", "wel"));

    /** OMDb names that Java knows under another name. */
    private static final Map<String, String> ALIASES = Map.of(
            "mandarin", "chinese", "cantonese", "chinese", "farsi", "persian", "castilian", "spanish");

    private AudioLanguages() {
    }

    /** Preferred audio languages, best first: the original language, then English. */
    static List<String> preferred(String originalLanguage) {
        List<String> codes = new ArrayList<>();
        if (originalLanguage != null) {
            String name = ALIASES.getOrDefault(originalLanguage.toLowerCase(Locale.ROOT), originalLanguage);
            for (String code : Locale.getISOLanguages()) {
                Locale locale = Locale.of(code);
                if (locale.getDisplayLanguage(Locale.ENGLISH).equalsIgnoreCase(name)) {
                    String iso3 = locale.getISO3Language();
                    codes.add(iso3);
                    if (BIBLIOGRAPHIC_CODES.containsKey(iso3)) {
                        codes.add(BIBLIOGRAPHIC_CODES.get(iso3));
                    }
                    codes.add(code);
                    break;
                }
            }
        }
        ENGLISH.stream().filter(code -> !codes.contains(code)).forEach(codes::add);
        return codes;
    }
}
