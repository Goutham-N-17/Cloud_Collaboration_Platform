package com.collab.sharing;

import com.collab.common.RateLimiter;
import com.collab.common.Secrets;
import com.collab.file.DownloadTickets;
import com.collab.file.FileEntry;
import com.collab.security.ClientAddress;
import com.collab.security.CurrentUser;
import com.collab.security.TokenService;
import com.collab.versioning.VersionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class SharingController {
    private final SharingService sharing;
    private final DownloadTickets tickets;
    private final VersionService versions;
    private final TokenService tokens;
    private final RateLimiter limiter;
    private final ClientAddress address;

    public SharingController(SharingService sharing, DownloadTickets tickets, VersionService versions, TokenService tokens, RateLimiter limiter, ClientAddress address) {
        this.sharing = sharing;
        this.tickets = tickets;
        this.versions = versions;
        this.tokens = tokens;
        this.limiter = limiter;
        this.address = address;
    }

    public record Grant(@NotBlank @Size(max = 254) String recipient, @NotNull PermissionLevel level) { }

    public record Level(@NotNull PermissionLevel level) { }

    public record NewLink(@NotNull @Min(1) @Max(90) Integer expiresInDays, @Size(max = 72) String password) { }

    public record OpenLink(@NotBlank @Size(max = 100) String token, @Size(max = 72) String password) { }

    @GetMapping("/files/{id}/permissions")
    public List<SharingService.GrantView> grants(@CurrentUser UUID user, @PathVariable UUID id) {
        return sharing.grants(user, id);
    }

    @PostMapping("/files/{id}/permissions")
    @ResponseStatus(HttpStatus.CREATED)
    public SharingService.GrantView grant(@CurrentUser UUID user, @PathVariable UUID id, @Valid @RequestBody Grant body) {
        limiter.check("grant", user.toString(), 60, Duration.ofMinutes(10));
        return sharing.grant(user, id, body.recipient(), body.level());
    }

    @PatchMapping("/files/{id}/permissions/{permissionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void change(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable UUID permissionId, @Valid @RequestBody Level body) {
        sharing.changeGrant(user, id, permissionId, body.level());
    }

    @DeleteMapping("/files/{id}/permissions/{permissionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable UUID permissionId) {
        sharing.revokeGrant(user, id, permissionId);
    }

    @GetMapping("/files/{id}/share-links")
    public List<SharingService.LinkView> links(@CurrentUser UUID user, @PathVariable UUID id) {
        return sharing.links(user, id);
    }

    @PostMapping("/files/{id}/share-links")
    @ResponseStatus(HttpStatus.CREATED)
    public SharingService.CreatedLink createLink(@CurrentUser UUID user, @PathVariable UUID id, @Valid @RequestBody NewLink body) {
        return sharing.createLink(user, id, body.expiresInDays(), body.password());
    }

    @DeleteMapping("/share-links/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeLink(@CurrentUser UUID user, @PathVariable UUID id) {
        sharing.revokeLink(user, id);
    }

    // ---- without an account: the X-Link-Access token comes from /shared/access

    @PostMapping("/shared/access")
    public SharingService.LinkAccess open(@Valid @RequestBody OpenLink body, HttpServletRequest request) {
        limiter.check("link-ip", address.of(request), 120, Duration.ofMinutes(10));
        if (body.password() != null && !body.password().isEmpty()) {
            limiter.check("link-password", Secrets.sha256Hex(body.token()), 10, Duration.ofMinutes(10));
        }
        return sharing.open(body.token(), body.password());
    }

    @GetMapping("/shared/folders/{id}")
    public List<SharingService.SharedItem> children(@RequestHeader("X-Link-Access") String token, @PathVariable UUID id) {
        return sharing.children(token, id);
    }

    @PostMapping("/shared/files/{id}/download-url")
    public DownloadTickets.Ticket download(@RequestHeader("X-Link-Access") String token, @PathVariable UUID id) {
        FileEntry file = sharing.requireShared(token, id);
        UUID link = UUID.fromString(tokens.verify(TokenService.LINK, token).getSubject());
        return tickets.forLink(link, versions.currentContent(file).versionId());
    }
}
