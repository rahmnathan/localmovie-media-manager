package com.github.rahmnathan.localmovie.media.omdb;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OmdbResponseTest {

    private static int minutes(String runtime) {
        OmdbResponse response = new OmdbResponse();
        response.setRuntime(runtime);
        return response.getRuntimeMinutes();
    }

    @Test
    void parsesRuntimeFormats() {
        assertEquals(148, minutes("148 min"));
        assertEquals(45, minutes("45 min"));
        assertEquals(90, minutes("1 h 30 min"));
        assertEquals(120, minutes("2 h"));
        assertEquals(0, minutes("N/A"));
        assertEquals(0, minutes(""));
        assertEquals(0, minutes(null));
    }
}
