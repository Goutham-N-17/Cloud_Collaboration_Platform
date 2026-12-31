package com.collab.worker;

import com.collab.common.ApiException;
import com.collab.common.CollabProperties;
import com.collab.common.Secrets;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * Called by QueueForge workers to run one attempt. The ingress never routes /internal, and the
 * caller needs the internal token. 200: done. 422: permanent failure. 503: try again.
 */
@Hidden
@RestController
public class InternalTaskController {
    private final TaskExecutor tasks;
    private final String token;
    private final boolean enabled;

    public InternalTaskController(TaskExecutor tasks, CollabProperties properties) {
        this.tasks = tasks;
        this.token = properties.security().internalToken();
        this.enabled = properties.runsWorker();
    }

    @PostMapping("/internal/v1/tasks/{id}")
    public ResponseEntity<Map<String, String>> run(@PathVariable UUID id, @RequestHeader(name = "X-Internal-Token", required = false) String given) {
        if (!enabled || !Secrets.sameSecret(token, given)) {
            throw ApiException.notFound("Page");
        }
        try {
            tasks.execute(id);
            return ResponseEntity.ok(Map.of("status", "SUCCEEDED"));
        } catch (TaskFailure e) {
            return ResponseEntity.status(e.permanent() ? 422 : 503).body(Map.of("code", e.code(), "message", e.getMessage()));
        }
    }
}
