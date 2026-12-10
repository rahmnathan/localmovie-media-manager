package com.github.rahmnathan.localmovie.geo;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeoLocationServiceTest {
    private static final String TEST_DB = Path.of("src/test/resources/geoip/GeoIP2-City-Test.mmdb").toAbsolutePath().toString();

    @Test
    void looksUpCityInDatabase() {
        Optional<GeoLocation> location = new GeoLocationService(TEST_DB).lookup("81.2.69.142");

        assertTrue(location.isPresent());
        assertEquals("London", location.get().city());
        assertEquals("United Kingdom", location.get().country());
        assertEquals("England", location.get().region());
    }

    @Test
    void unknownAddressIsEmpty() {
        assertTrue(new GeoLocationService(TEST_DB).lookup("203.0.113.1").isEmpty());
    }

    @Test
    void privateAndInvalidAddressesAreEmpty() {
        GeoLocationService service = new GeoLocationService(TEST_DB);
        assertTrue(service.lookup("10.42.0.1").isEmpty());
        assertTrue(service.lookup("192.168.1.10").isEmpty());
        assertTrue(service.lookup("127.0.0.1").isEmpty());
        assertTrue(service.lookup("").isEmpty());
        assertTrue(service.lookup(null).isEmpty());
        assertTrue(service.lookup("example.com").isEmpty());
    }

    @Test
    void missingDatabaseIsEmpty() {
        assertTrue(new GeoLocationService("/nonexistent/db.mmdb").lookup("81.2.69.142").isEmpty());
    }

    @Test
    void classifiesPublicAddresses() throws Exception {
        assertTrue(GeoLocationService.isPublic(InetAddress.getByName("81.2.69.142")));
        assertTrue(GeoLocationService.isPublic(InetAddress.getByName("2001:4860:4860::8888")));
        assertFalse(GeoLocationService.isPublic(InetAddress.getByName("100.64.1.1")));
        assertFalse(GeoLocationService.isPublic(InetAddress.getByName("fd00::1")));
        assertFalse(GeoLocationService.isPublic(InetAddress.getByName("172.16.0.1")));
    }
}
