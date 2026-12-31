package com.collab.comment;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CommentRepository extends JpaRepository<Comment, UUID> {
    @Query("""
            SELECT new com.collab.comment.CommentView(c.id, c.parentCommentId, c.userId, p.displayName, c.content, c.createdAt, c.editedAt, c.deletedAt)
            FROM Comment c JOIN UserProfile p ON p.userId = c.userId WHERE c.fileId = :file ORDER BY c.createdAt, c.id LIMIT 500""")
    List<CommentView> ofFile(UUID file);

    Optional<Comment> findByIdAndFileIdAndDeletedAtIsNull(UUID id, UUID fileId);
}
