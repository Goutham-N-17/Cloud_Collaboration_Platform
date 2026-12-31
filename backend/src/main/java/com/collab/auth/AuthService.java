package com.collab.auth;

import com.collab.common.ApiException;
import com.collab.common.AuditService;
import com.collab.common.CollabProperties;
import com.collab.common.Secrets;
import com.collab.jobs.JobService;
import com.collab.jobs.JobType;
import com.collab.user.User;
import com.collab.user.UserProfile;
import com.collab.user.UserProfileRepository;
import com.collab.user.UserRepository;
import com.collab.user.UserService;
import com.collab.workspace.WorkspaceService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
public class AuthService {
    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final WorkspaceService workspaces;
    private final SessionService sessions;
    private final JobService jobs;
    private final PasswordEncoder passwords;
    private final AuditService audit;
    private final JdbcClient jdbc;
    private final CollabProperties properties;
    private final String dummyHash;

    public AuthService(UserRepository users, UserProfileRepository profiles, WorkspaceService workspaces, SessionService sessions,
                       JobService jobs, PasswordEncoder passwords, AuditService audit, JdbcClient jdbc, CollabProperties properties) {
        this.users = users;
        this.profiles = profiles;
        this.workspaces = workspaces;
        this.sessions = sessions;
        this.jobs = jobs;
        this.passwords = passwords;
        this.audit = audit;
        this.jdbc = jdbc;
        this.properties = properties;
        this.dummyHash = passwords.encode(Secrets.randomToken());
    }

    /** Creates the account, its profile and its personal drive in one transaction. */
    @Transactional
    public SessionService.Issued register(String email, String username, String password, String displayName, String userAgent) {
        User user;
        try {
            user = users.saveAndFlush(new User(UserService.normalize(email), UserService.normalize(username), passwords.encode(password)));
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("ACCOUNT_EXISTS", "This e-mail address or username is already in use");
        }
        profiles.saveAndFlush(new UserProfile(user.getId(), displayName.strip()));
        workspaces.createPersonal(user.getId());
        audit.record(user.getId(), "REGISTERED", "USER", user.getId(), null);
        return sessions.open(user.getId(), userAgent);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public SessionService.Issued login(String login, String password, String userAgent) {
        String name = UserService.normalize(login);
        User user = (name.contains("@") ? users.findByEmail(name) : users.findByUsername(name)).orElse(null);
        // An unknown account costs the same time as a wrong password.
        boolean matches = passwords.matches(password, user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !matches || !user.isActive()) {
            audit.record(user == null ? null : user.getId(), "LOGIN_FAILED", "USER", user == null ? null : user.getId(), null);
            throw ApiException.unauthenticated("INVALID_CREDENTIALS", "The login or password is wrong");
        }
        audit.record(user.getId(), "LOGIN", "USER", user.getId(), null);
        return sessions.open(user.getId(), userAgent);
    }

    /** Answers the same way whether or not the account exists. */
    @Transactional
    public void forgotPassword(String email) {
        users.findByEmail(UserService.normalize(email)).filter(User::isActive).ifPresent(user -> {
            UUID id = UUID.randomUUID();
            jdbc.sql("INSERT INTO password_reset_tokens (id, user_id, token_hash, expires_at) VALUES (?, ?, ?, ?)")
                    .params(id, user.getId(), Secrets.sha256Hex(resetToken(id)),
                            Timestamp.from(Instant.now().plus(properties.security().resetTokenTtl()))).update();
            jobs.enqueue(JobType.EMAIL_NOTIFICATION, "reset:" + id, id, null, null, Map.of("template", "PASSWORD_RESET", "userId", user.getId().toString()));
            audit.record(user.getId(), "PASSWORD_RESET_REQUESTED", "USER", user.getId(), null);
        });
    }

    /**
     * The token is derived from its ID, so the mail job can rebuild it and no copy of the secret
     * is ever stored in a job or in the queue.
     */
    public String resetToken(UUID id) {
        return id + "." + Secrets.hex(Secrets.hmac("HmacSHA256", properties.security().signingSecret(), "password-reset:" + id));
    }

    @Transactional
    public void resetPassword(String token, String newPassword) {
        UUID userId = jdbc.sql("UPDATE password_reset_tokens SET used_at = now() WHERE token_hash = ? AND used_at IS NULL AND expires_at > now() RETURNING user_id")
                .param(Secrets.sha256Hex(token)).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.badRequest("INVALID_RESET_TOKEN", "This reset link is no longer valid. Request a new one."));
        users.findById(userId).orElseThrow().setPasswordHash(passwords.encode(newPassword));
        sessions.revokeAll(userId);
        audit.record(userId, "PASSWORD_RESET", "USER", userId, null);
    }
}
