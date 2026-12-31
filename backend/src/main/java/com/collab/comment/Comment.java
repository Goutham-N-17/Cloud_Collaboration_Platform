package com.collab.comment;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "file_comments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Comment {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    private UUID fileId;
    private UUID userId;
    private UUID parentCommentId;
    private String content;
    private Instant createdAt;
    private Instant editedAt;
    private Instant deletedAt;

    public Comment(UUID fileId, UUID userId, UUID parentCommentId, String content) {
        this.fileId = fileId;
        this.userId = userId;
        this.parentCommentId = parentCommentId;
        this.content = content;
        this.createdAt = Instant.now();
    }

    public void edit(String newContent) {
        content = newContent;
        editedAt = Instant.now();
    }

    /** The row stays so that replies keep their place; the text is gone. */
    public void delete() {
        content = "";
        deletedAt = Instant.now();
    }
}
