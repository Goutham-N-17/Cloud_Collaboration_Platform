package com.collab.file;

import com.collab.common.CollabProperties;
import com.collab.security.TokenService;
import com.collab.sharing.AccessService;
import com.collab.sharing.PermissionLevel;
import com.collab.sharing.SharingService;
import com.collab.versioning.VersionService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * URLs a browser can open without an Authorization header, for downloads and video players. They
 * expire after a minute, and the right to see the file is checked again when one is used.
 */
@Component
public class DownloadTickets {
    private final TokenService tokens;
    private final AccessService access;
    private final SharingService sharing;
    private final VersionService versions;
    private final Duration ttl;

    public DownloadTickets(TokenService tokens, AccessService access, SharingService sharing, VersionService versions, CollabProperties properties) {
        this.tokens = tokens;
        this.access = access;
        this.sharing = sharing;
        this.versions = versions;
        this.ttl = properties.security().downloadTicketTtl();
    }

    public record Ticket(String url) { }

    public Ticket forUser(UUID user, UUID version, boolean inline) {
        return issue("user", user, version, inline);
    }

    public Ticket forLink(UUID link, UUID version) {
        return issue("link", link, version, false);
    }

    private Ticket issue(String kind, UUID holder, UUID version, boolean inline) {
        String token = tokens.issue(TokenService.DOWNLOAD, version.toString(), ttl, Map.of(kind, holder.toString(), "inline", inline));
        return new Ticket("/api/v1/downloads/" + token);
    }

    public record Redeemed(VersionService.Content content, boolean inline) { }

    public Redeemed redeem(String token) {
        Jwt ticket = tokens.verify(TokenService.DOWNLOAD, token);
        VersionService.Content content = versions.content(UUID.fromString(ticket.getSubject()))
                .orElseThrow(() -> com.collab.common.ApiException.notFound("File")).requireAvailable();
        if (ticket.hasClaim("user")) {
            access.require(UUID.fromString(ticket.getClaimAsString("user")), content.fileId(), PermissionLevel.VIEWER);
        } else {
            sharing.requireShared(UUID.fromString(ticket.getClaimAsString("link")), content.fileId());
        }
        return new Redeemed(content, Boolean.TRUE.equals(ticket.getClaimAsBoolean("inline")));
    }
}
