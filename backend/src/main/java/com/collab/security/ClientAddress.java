package com.collab.security;

import com.collab.common.CollabProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/** The address used for rate limits. X-Real-IP counts only when our own proxy sets it. */
@Component
public class ClientAddress {
    private final boolean trustedProxy;

    public ClientAddress(CollabProperties properties) {
        trustedProxy = properties.security().trustedProxy();
    }

    public String of(HttpServletRequest request) {
        String forwarded = trustedProxy ? request.getHeader("X-Real-IP") : null;
        return forwarded != null ? forwarded : request.getRemoteAddr();
    }
}
