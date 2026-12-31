package com.collab.auth;

import com.collab.common.ApiException;
import com.collab.common.AuditService;
import com.collab.common.CollabProperties;
import com.collab.common.Secrets;
import com.collab.security.TokenService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sessions with rotating refresh tokens. Every refresh replaces the token; seeing a replaced
 * token again means it was copied, so the whole session is revoked.
 */
@Service
public class SessionService {
    private final JdbcClient jdbc;
    private final TokenService tokens;
    private final AuditService audit;
    private final CollabProperties.Security settings;

    public SessionService(JdbcClient jdbc, TokenService tokens, AuditService audit, CollabProperties properties) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.audit = audit;
        this.settings = properties.security();
    }

    public record Issued(String accessToken, long expiresInSeconds, String refreshToken) { }

    public record SessionView(UUID id, String userAgent, Instant createdAt, Instant lastUsedAt, boolean current) { }

    private record Row(UUID id, UUID userId, UUID sessionId, Instant expiresAt, Instant replacedAt, Instant revokedAt, String userStatus) { }

    @Transactional
    public Issued open(UUID userId, String userAgent) {
        return issue(userId, UUID.randomUUID(), userAgent);
    }

    /** noRollbackFor: the revocation after a detected replay has to be committed. */
    @Transactional(noRollbackFor = ApiException.class)
    public Issued refresh(String refreshToken, String userAgent) {
        // The row lock makes two simultaneous refreshes with one token take turns.
        Row row = jdbc.sql("""
                SELECT t.id, t.user_id, t.session_id, t.expires_at, t.replaced_at, t.revoked_at, u.status AS user_status
                FROM refresh_tokens t JOIN users u ON u.id = t.user_id WHERE t.token_hash = ? FOR UPDATE OF t""")
                .param(Secrets.sha256Hex(refreshToken)).query(Row.class).optional().orElseThrow(SessionService::expired);
        if (row.replacedAt() != null) {
            revoke(row.userId(), row.sessionId());
            audit.record(row.userId(), "REFRESH_TOKEN_REPLAYED", "SESSION", row.sessionId(), null);
            throw expired();
        }
        if (row.revokedAt() != null || row.expiresAt().isBefore(Instant.now()) || !"ACTIVE".equals(row.userStatus())) {
            throw expired();
        }
        jdbc.sql("UPDATE refresh_tokens SET replaced_at = now() WHERE id = ?").param(row.id()).update();
        return issue(row.userId(), row.sessionId(), userAgent);
    }

    @Transactional
    public void logout(String refreshToken) {
        jdbc.sql("SELECT user_id, session_id FROM refresh_tokens WHERE token_hash = ?").param(Secrets.sha256Hex(refreshToken))
                .query((rs, i) -> List.of(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).optional().ifPresent(ids -> {
                    revoke(ids.get(0), ids.get(1));
                    audit.record(ids.get(0), "LOGOUT", "SESSION", ids.get(1), null);
                });
    }

    public List<SessionView> list(UUID userId, String currentSession) {
        return jdbc.sql("""
                SELECT session_id, max(user_agent) AS user_agent, min(created_at) AS created_at, max(created_at) AS last_used
                FROM refresh_tokens WHERE user_id = ? GROUP BY session_id
                HAVING bool_and(revoked_at IS NULL) AND max(expires_at) > now() ORDER BY last_used DESC LIMIT 50""")
                .param(userId).query((rs, i) -> {
                    UUID id = rs.getObject("session_id", UUID.class);
                    return new SessionView(id, rs.getString("user_agent"), rs.getTimestamp("created_at").toInstant(),
                            rs.getTimestamp("last_used").toInstant(), id.toString().equals(currentSession));
                }).list();
    }

    @Transactional
    public void revokeSession(UUID userId, UUID sessionId) {
        if (revoke(userId, sessionId) == 0) {
            throw ApiException.notFound("Session");
        }
        audit.record(userId, "SESSION_REVOKED", "SESSION", sessionId, null);
    }

    @Transactional
    public void revokeAll(UUID userId) {
        jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL").param(userId).update();
    }

    private int revoke(UUID userId, UUID sessionId) {
        return jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = ? AND session_id = ? AND revoked_at IS NULL")
                .params(userId, sessionId).update();
    }

    private Issued issue(UUID userId, UUID sessionId, String userAgent) {
        String refresh = Secrets.randomToken();
        Instant now = Instant.now();
        String agent = userAgent == null ? null : userAgent.substring(0, Math.min(200, userAgent.length()));
        jdbc.sql("INSERT INTO refresh_tokens (id, user_id, session_id, token_hash, user_agent, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), userId, sessionId, Secrets.sha256Hex(refresh), agent,
                        Timestamp.from(now), Timestamp.from(now.plus(settings.refreshTokenTtl()))).update();
        String access = tokens.issue(TokenService.ACCESS, userId.toString(), settings.accessTokenTtl(), Map.of("sid", sessionId.toString()));
        return new Issued(access, settings.accessTokenTtl().toSeconds(), refresh);
    }

    private static ApiException expired() {
        return ApiException.unauthenticated("SESSION_EXPIRED", "Your session has ended. Sign in again.");
    }
}
