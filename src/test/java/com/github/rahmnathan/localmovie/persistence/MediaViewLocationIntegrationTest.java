package com.github.rahmnathan.localmovie.persistence;

import com.github.rahmnathan.localmovie.BaseIntegrationTest;
import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.media.exception.InvalidMediaException;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "localmovies.geoip.database-path=src/test/resources/geoip/GeoIP2-City-Test.mmdb")
class MediaViewLocationIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private MediaPersistenceService mediaPersistenceService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void positionUpdateStoresLocationAndPublicViewHidesIdentity() throws InvalidMediaException {
        MediaFile mediaFile = mediaPersistenceService.getMediaFileByPath(MediaPath.parse("Movies/300.mkv")).orElseThrow();
        String userId = "location-test-" + UUID.randomUUID();

        MockHttpServletRequest request = new MockHttpServletRequest();
        // Envoy appends the real client last; the first entry is client-supplied and must be ignored
        request.addHeader("x-forwarded-for", "1.2.3.4, 81.2.69.142");
        request.addHeader("User-Agent", "okhttp/4.12.0");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        mediaPersistenceService.addView(mediaFile.getMediaFileId(), userId, 120.0, 6000.0);

        Map<String, Object> stored = jdbcTemplate.queryForMap(
                "SELECT mv.client_ip, mv.city, mv.country, mv.user_agent, mu.id AS user_pk FROM media_view mv " +
                        "JOIN media_user mu ON mu.id = mv.media_user_id WHERE mu.user_id = ?", userId);
        assertEquals("81.2.69.142", stored.get("client_ip"));
        assertEquals("London", stored.get("city"));
        assertEquals("United Kingdom", stored.get("country"));
        assertEquals("okhttp/4.12.0", stored.get("user_agent"));

        Map<String, Object> publicRow = jdbcTemplate.queryForMap(
                "SELECT * FROM media_view_locations WHERE account = ?", "Account " + stored.get("user_pk"));
        assertEquals("London", publicRow.get("city"));
        assertEquals("England", publicRow.get("region"));
        assertEquals("Android app", publicRow.get("device"));
        assertNotNull(publicRow.get("title"));
        assertNotNull(publicRow.get("latitude"));
        assertNotNull(publicRow.get("last_watched"));

        List<String> columns = jdbcTemplate.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_name = 'media_view_locations'", String.class);
        assertFalse(columns.contains("client_ip"), "public view must not expose IPs");
        assertFalse(columns.contains("user_agent"), "public view must not expose raw user agents");
        assertTrue(columns.stream().noneMatch(c -> c.contains("user_id")), "public view must not expose user names");
    }
}
