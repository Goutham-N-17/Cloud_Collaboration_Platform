package com.collab.user;

import com.collab.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class UserService {
    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final JdbcClient jdbc;

    public UserService(UserRepository users, UserProfileRepository profiles, JdbcClient jdbc) {
        this.users = users;
        this.profiles = profiles;
        this.jdbc = jdbc;
    }

    public record Me(UUID id, String email, String username, String displayName, boolean emailNotifications, UUID avatar) { }

    /** What other users may see. The e-mail address is deliberately missing. The avatar is null, or changes with every new picture. */
    public record PublicUser(UUID id, String username, String displayName, UUID avatar) { }

    @Transactional(readOnly = true)
    public Me me(UUID userId) {
        User user = users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        UserProfile profile = profiles.findById(userId).orElseThrow();
        return new Me(user.getId(), user.getEmail(), user.getUsername(), profile.getDisplayName(), profile.isEmailNotifications(), profile.getAvatarKey());
    }

    @Transactional
    public Me update(UUID userId, String displayName, Boolean emailNotifications) {
        UserProfile profile = profiles.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        if (displayName != null) {
            profile.setDisplayName(displayName.strip());
        }
        if (emailNotifications != null) {
            profile.setEmailNotifications(emailNotifications);
        }
        return me(userId);
    }

    /** Prefix search on the username only, with a small result, so accounts cannot be harvested. */
    public List<PublicUser> search(UUID self, String query) {
        String prefix = normalize(query);
        if (prefix.length() < 3) {
            throw ApiException.badRequest("QUERY_TOO_SHORT", "Type at least three characters");
        }
        return jdbc.sql("""
                SELECT u.id, u.username, p.display_name, p.avatar_key AS avatar FROM users u JOIN user_profiles p ON p.user_id = u.id
                WHERE u.username LIKE :prefix AND u.status = 'ACTIVE' AND u.id <> :self ORDER BY u.username LIMIT 10""")
                .param("prefix", escapeLike(prefix) + "%").param("self", self).query(PublicUser.class).list();
    }

    /** Accepts a username or an exact e-mail address. */
    @Transactional(readOnly = true)
    public User find(String usernameOrEmail) {
        String value = normalize(usernameOrEmail);
        return (value.contains("@") ? users.findByEmail(value) : users.findByUsername(value))
                .filter(User::isActive).orElseThrow(() -> ApiException.notFound("User"));
    }

    public PublicUser publicUser(UUID id) {
        return jdbc.sql("SELECT u.id, u.username, p.display_name, p.avatar_key AS avatar FROM users u JOIN user_profiles p ON p.user_id = u.id WHERE u.id = ?")
                .param(id).query(PublicUser.class).optional().orElseThrow(() -> ApiException.notFound("User"));
    }

    public static String normalize(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    public static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
