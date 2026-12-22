package com.github.rahmnathan.localmovie.persistence;

import com.github.rahmnathan.localmovie.geo.GeoLocation;
import com.github.rahmnathan.localmovie.geo.GeoLocationService;
import com.github.rahmnathan.localmovie.persistence.entity.MediaView;
import com.github.rahmnathan.localmovie.web.filter.ClientInfoProvider;
import com.github.rahmnathan.localmovie.web.filter.ClientInfoProvider.ClientInfo;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MediaViewClientLocationTest {
    private final ClientInfoProvider clientInfoProvider = mock(ClientInfoProvider.class);
    private final GeoLocationService geoLocationService = mock(GeoLocationService.class);
    private final MediaViewService service = new MediaViewService(null, null, null, null, clientInfoProvider, geoLocationService, null);

    @Test
    void recordsClientAndLocation() {
        when(clientInfoProvider.current()).thenReturn(Optional.of(new ClientInfo("81.2.69.142", "okhttp/4.12.0")));
        when(geoLocationService.lookup("81.2.69.142")).thenReturn(Optional.of(new GeoLocation("London", "England", "United Kingdom", 51.5142, -0.0931)));
        MediaView view = new MediaView();

        service.updateClientLocation(view);

        assertEquals("81.2.69.142", view.getClientIp());
        assertEquals("okhttp/4.12.0", view.getUserAgent());
        assertEquals("London", view.getCity());
        assertEquals("England", view.getRegion());
        assertEquals("United Kingdom", view.getCountry());
        assertEquals(51.5142, view.getLatitude());
    }

    @Test
    void sameIpIsNotLookedUpAgain() {
        when(clientInfoProvider.current()).thenReturn(Optional.of(new ClientInfo("81.2.69.142", "okhttp/4.12.0")));
        when(geoLocationService.lookup("81.2.69.142")).thenReturn(Optional.of(new GeoLocation("London", "England", "United Kingdom", 51.5, -0.09)));
        MediaView view = new MediaView();

        service.updateClientLocation(view);
        service.updateClientLocation(view);

        verify(geoLocationService, times(1)).lookup("81.2.69.142");
    }

    @Test
    void newIpWithoutLocationClearsOldLocation() {
        when(clientInfoProvider.current()).thenReturn(Optional.of(new ClientInfo("10.0.0.9", "Mozilla/5.0")));
        when(geoLocationService.lookup("10.0.0.9")).thenReturn(Optional.empty());
        MediaView view = new MediaView();
        view.setClientIp("81.2.69.142");
        view.setCity("London");
        view.setCountry("United Kingdom");

        service.updateClientLocation(view);

        assertEquals("10.0.0.9", view.getClientIp());
        assertNull(view.getCity());
        assertNull(view.getCountry());
    }

    @Test
    void noRequestLeavesViewUnchanged() {
        when(clientInfoProvider.current()).thenReturn(Optional.empty());
        MediaView view = new MediaView();

        service.updateClientLocation(view);

        assertNull(view.getClientIp());
        verify(geoLocationService, never()).lookup(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void longUserAgentIsTruncated() {
        when(clientInfoProvider.current()).thenReturn(Optional.of(new ClientInfo(null, "x".repeat(600))));
        MediaView view = new MediaView();

        service.updateClientLocation(view);

        assertEquals(512, view.getUserAgent().length());
        assertNull(view.getClientIp());
    }
}
