package com.github.rahmnathan.localmovie.media.job;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AudioLanguagesTest {

    @Test
    void prefersOriginalLanguageThenEnglish() {
        assertEquals(List.of("eng", "en"), AudioLanguages.preferred("English"));
        assertEquals(List.of("spa", "es", "eng", "en"), AudioLanguages.preferred("Spanish"));
        assertEquals(List.of("fra", "fre", "fr", "eng", "en"), AudioLanguages.preferred("French"));
        assertEquals(List.of("zho", "chi", "zh", "eng", "en"), AudioLanguages.preferred("Mandarin"));
    }

    @Test
    void fallsBackToEnglish() {
        assertEquals(List.of("eng", "en"), AudioLanguages.preferred(null));
        assertEquals(List.of("eng", "en"), AudioLanguages.preferred("Klingon"));
    }
}
