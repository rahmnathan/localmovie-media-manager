package com.github.rahmnathan.localmovie.web.filter;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;

/** Client address and user agent of the HTTP request being handled on the current thread, if any. */
@Component
public class ClientInfoProvider {

    public record ClientInfo(String ip, String userAgent) {
    }

    public Optional<ClientInfo> current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return Optional.empty();
        }
        HttpServletRequest request = attributes.getRequest();
        return Optional.of(new ClientInfo(LoggingFilter.getClientAddress(request), request.getHeader(HttpHeaders.USER_AGENT)));
    }
}
