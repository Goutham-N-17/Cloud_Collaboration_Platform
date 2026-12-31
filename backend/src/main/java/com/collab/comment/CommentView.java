package com.collab.comment;

import java.time.Instant;
import java.util.UUID;

public record CommentView(UUID id, UUID parentCommentId, UUID authorId, String authorName, String content, Instant createdAt, Instant editedAt, Instant deletedAt) { }
