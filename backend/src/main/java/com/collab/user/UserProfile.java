package com.collab.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.domain.Persistable;

import java.util.UUID;

@Entity
@Table(name = "user_profiles")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserProfile implements Persistable<UUID> {
    @Id
    private UUID userId;
    private String displayName;
    private boolean emailNotifications = true;
    /** Written only by AvatarService. */
    @Column(insertable = false, updatable = false)
    private UUID avatarKey;
    @jakarta.persistence.Transient
    private boolean fresh;

    public UserProfile(UUID userId, String displayName) {
        this.userId = userId;
        this.displayName = displayName;
        this.fresh = true;
    }

    @Override
    public UUID getId() { return userId; }

    /** The ID is assigned, so JPA has to be told when to insert. */
    @Override
    public boolean isNew() { return fresh; }
}
