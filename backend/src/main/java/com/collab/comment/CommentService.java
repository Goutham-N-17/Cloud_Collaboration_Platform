package com.collab.comment;

import com.collab.common.ApiException;
import com.collab.file.ActivityService;
import com.collab.file.FileEntry;
import com.collab.notification.NotificationService;
import com.collab.sharing.AccessService;
import com.collab.sharing.PermissionLevel;
import com.collab.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class CommentService {
    private final CommentRepository comments;
    private final AccessService access;
    private final ActivityService activity;
    private final NotificationService notifications;
    private final UserService users;

    public CommentService(CommentRepository comments, AccessService access, ActivityService activity, NotificationService notifications, UserService users) {
        this.comments = comments;
        this.access = access;
        this.activity = activity;
        this.notifications = notifications;
        this.users = users;
    }

    public List<CommentView> list(UUID user, UUID file) {
        access.require(user, file, PermissionLevel.VIEWER);
        return comments.ofFile(file);
    }

    @Transactional
    public UUID add(UUID user, UUID file, UUID parent, String content) {
        FileEntry entry = access.require(user, file, PermissionLevel.COMMENTER).entry();
        if (parent != null) {
            find(file, parent);
        }
        Comment saved = comments.saveAndFlush(new Comment(file, user, parent, content.strip()));
        activity.record(entry, user, "COMMENTED");
        // The owner may have lost access since creating the file.
        if (!entry.ownerId().equals(user) && access.resolve(entry.ownerId(), file).level().allows(PermissionLevel.VIEWER)) {
            notifications.notify(entry.ownerId(), "COMMENT_ADDED", Map.of("file", entry.name(), "author", users.publicUser(user).displayName()), "comment:" + saved.getId());
        }
        return saved.getId();
    }

    @Transactional
    public void edit(UUID user, UUID file, UUID id, String content) {
        access.require(user, file, PermissionLevel.COMMENTER);
        Comment comment = find(file, id);
        if (!comment.getUserId().equals(user)) {
            throw ApiException.forbidden("Only the author can edit a comment");
        }
        comment.edit(content.strip());
    }

    /** Authors remove their own comments; the owner of the file may remove any. */
    @Transactional
    public void delete(UUID user, UUID file, UUID id) {
        PermissionLevel level = access.require(user, file, PermissionLevel.COMMENTER).level();
        Comment comment = find(file, id);
        if (!comment.getUserId().equals(user) && level != PermissionLevel.OWNER) {
            throw ApiException.forbidden("Only the author or the owner of the file can delete a comment");
        }
        comment.delete();
    }

    private Comment find(UUID file, UUID id) {
        return comments.findByIdAndFileIdAndDeletedAtIsNull(id, file).orElseThrow(() -> ApiException.notFound("Comment"));
    }
}
