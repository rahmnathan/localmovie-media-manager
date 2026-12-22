package com.github.rahmnathan.localmovie.data;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MediaPathJobIdTest {
    private static final String LONG_PATH = "/media/LocalMedia/Series/Star Wars The Clone Wars/Season 1/S01E0";

    @Test
    void shortPathsAreUnchanged() throws Exception {
        assertEquals("Movies-Ray-Gunn--2026--mkv", MediaPath.parse("/media/LocalMedia/Movies/Ray Gunn (2026).mkv").asJobId());
    }

    @Test
    void longPathsFitKubernetesLabelsAndStayUnique() throws Exception {
        String first = MediaPath.parse(LONG_PATH + "1 - A very long episode name.mkv").asJobId();
        String second = MediaPath.parse(LONG_PATH + "1 - A very long episode name, part two.mkv").asJobId();

        assertTrue(first.matches("[A-Za-z0-9][A-Za-z0-9-]{0,61}[A-Za-z0-9]"), first);
        assertNotEquals(first, second);
        assertEquals(first, MediaPath.parse(LONG_PATH + "1 - A very long episode name.mkv").asJobId());
    }
}
