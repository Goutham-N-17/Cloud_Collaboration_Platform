package com.collab.comment;

import com.collab.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/files/{fileId}/comments")
public class CommentController {
    private final CommentService comments;

    public CommentController(CommentService comments) {
        this.comments = comments;
    }

    public record NewComment(@NotBlank @Size(max = 4000) String content, UUID parentCommentId) { }

    public record Edit(@NotBlank @Size(max = 4000) String content) { }

    @GetMapping
    public List<CommentView> list(@CurrentUser UUID user, @PathVariable UUID fileId) { return comments.list(user, fileId); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, UUID> add(@CurrentUser UUID user, @PathVariable UUID fileId, @Valid @RequestBody NewComment body) {
        return Map.of("id", comments.add(user, fileId, body.parentCommentId(), body.content()));
    }

    @PatchMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void edit(@CurrentUser UUID user, @PathVariable UUID fileId, @PathVariable UUID id, @Valid @RequestBody Edit body) { comments.edit(user, fileId, id, body.content()); }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@CurrentUser UUID user, @PathVariable UUID fileId, @PathVariable UUID id) { comments.delete(user, fileId, id); }
}
