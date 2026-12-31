package com.collab.user;

import com.collab.common.ApiException;
import com.collab.common.RateLimiter;
import com.collab.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {
    private final UserService users;
    private final AvatarService avatars;
    private final RateLimiter limiter;

    public UserController(UserService users, AvatarService avatars, RateLimiter limiter) {
        this.users = users;
        this.avatars = avatars;
        this.limiter = limiter;
    }

    public record UpdateProfile(@Size(min = 1, max = 80) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String displayName,
                                Boolean emailNotifications) { }

    @GetMapping("/me")
    public UserService.Me me(@CurrentUser UUID user) {
        return users.me(user);
    }

    @PatchMapping("/me")
    public UserService.Me update(@CurrentUser UUID user, @Valid @RequestBody UpdateProfile body) {
        return users.update(user, body.displayName(), body.emailNotifications());
    }

    @PutMapping(value = "/me/avatar", consumes = "image/*")
    public UserService.Me setAvatar(@CurrentUser UUID user, InputStream picture) throws IOException {
        limiter.check("avatar", user.toString(), 20, Duration.ofHours(1));
        avatars.set(user, picture);
        return users.me(user);
    }

    @DeleteMapping("/me/avatar")
    public UserService.Me removeAvatar(@CurrentUser UUID user) {
        avatars.remove(user);
        return users.me(user);
    }

    @GetMapping("/{id}/avatar")
    public ResponseEntity<byte[]> avatar(@PathVariable UUID id) throws IOException {
        return avatars.read(id)
                .map(png -> ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate()).body(png))
                .orElseThrow(() -> ApiException.notFound("Picture"));
    }

    @GetMapping("/search")
    public List<UserService.PublicUser> search(@CurrentUser UUID user, @RequestParam("q") String query) {
        limiter.check("user-search", user.toString(), 60, Duration.ofMinutes(1));
        return users.search(user, query);
    }
}
