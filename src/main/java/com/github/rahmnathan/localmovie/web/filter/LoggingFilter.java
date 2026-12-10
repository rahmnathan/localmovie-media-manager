package com.github.rahmnathan.localmovie.web.filter;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;

import java.io.IOException;
import java.util.UUID;


@Slf4j
public class LoggingFilter implements Filter {
    public static final String X_CORRELATION_ID = "x-correlation-id";
    private static final String CLIENT_ADDRESS = "client-address";
    private static final String USER_AGENT = "user-agent";

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain filterChain) throws IOException, ServletException {
        try {
            final HttpServletRequest httpServletRequest = (HttpServletRequest) servletRequest;

            httpServletRequest.getHeaderNames().asIterator().forEachRemaining(header -> log.debug("{}: {}", header, httpServletRequest.getHeader(header)));

            MDC.put(X_CORRELATION_ID, getxCorrelationId(httpServletRequest));

            MDC.put(CLIENT_ADDRESS, getClientAddress(httpServletRequest));

            String userAgent = httpServletRequest.getHeader(HttpHeaders.USER_AGENT);
            MDC.put(USER_AGENT, userAgent);

            filterChain.doFilter(httpServletRequest, servletResponse);
        } finally {
            MDC.clear();
        }
    }

    /**
     * Client IP for logging. The Envoy gateway appends the address of the peer it received the
     * connection from (the real client, via PROXY protocol from HAProxy) to X-Forwarded-For, so the
     * last entry can't be spoofed by the client. Earlier entries can. This assumes the app is not
     * behind Cloudflare (movies.nathanrahm.com is DNS-only); behind it, the last entry would be a
     * Cloudflare edge IP.
     */
    static String getClientAddress(HttpServletRequest request) {
        String forwardedFor = request.getHeader("x-forwarded-for");
        if (StringUtils.isNotBlank(forwardedFor)) {
            String[] hops = forwardedFor.split(",");
            return hops[hops.length - 1].trim();
        }

        return request.getRemoteAddr();
    }

    private String getxCorrelationId(HttpServletRequest servletRequest) {
        String correlationId = servletRequest.getHeader(X_CORRELATION_ID);

        if (StringUtils.isBlank(correlationId)) {
            correlationId = servletRequest.getHeader("x-request-id");
        }

        if (StringUtils.isBlank(correlationId)) {
            correlationId = UUID.randomUUID().toString();
        }

        return correlationId;
    }
}