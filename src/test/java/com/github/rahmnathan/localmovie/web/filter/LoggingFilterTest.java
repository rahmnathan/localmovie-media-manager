package com.github.rahmnathan.localmovie.web.filter;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;

import static com.github.rahmnathan.localmovie.web.filter.LoggingFilter.X_CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LoggingFilterTest {
    private final LoggingFilter loggingFilter = new LoggingFilter();

    @Test
    void doFilterTest() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        String requestId = UUID.randomUUID().toString();
        request.addHeader(X_CORRELATION_ID, requestId);
        loggingFilter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(MDC.get(X_CORRELATION_ID));
    }

    @Test
    void clientAddressUsesLastForwardedForEntry() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("x-forwarded-for", "203.0.113.7");
        assertEquals("203.0.113.7", LoggingFilter.getClientAddress(request));
    }

    @Test
    void clientAddressIgnoresClientSuppliedForwardedForEntries() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        // Client sent a fake entry; Envoy appended the real peer address last
        request.addHeader("x-forwarded-for", "1.2.3.4, 198.51.100.20");
        assertEquals("198.51.100.20", LoggingFilter.getClientAddress(request));
    }

    @Test
    void clientAddressFallsBackToRemoteAddress() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.42.0.208");
        assertEquals("10.42.0.208", LoggingFilter.getClientAddress(request));
    }
}
