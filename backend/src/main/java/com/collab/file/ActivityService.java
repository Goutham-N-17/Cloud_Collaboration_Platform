package com.collab.file;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What happened to files, for users to read. Security history lives in audit_logs. */
@Service
public class ActivityService {
    private final JdbcClient jdbc;

    public ActivityService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ActivityView(long id, UUID fileId, String fileName, UUID actorId, String actorName, String action, Instant createdAt) { }

    public void record(FileEntry entry, UUID actor, String action) {
        record(entry.workspaceId(), entry.id(), entry.name(), actor, action);
    }

    public void record(UUID workspace, UUID file, String name, UUID actor, String action) {
        jdbc.sql("INSERT INTO file_activity (workspace_id, file_id, file_name, actor_id, action, created_at) VALUES (?, ?, ?, ?, ?, now())")
                .params(workspace, file, name, actor, action).update();
    }

    public List<ActivityView> ofFile(UUID file) {
        return list("a.file_id = ?", file);
    }

    public List<ActivityView> ofWorkspace(UUID workspace) {
        return list("a.workspace_id = ?", workspace);
    }

    private List<ActivityView> list(String condition, UUID id) {
        return jdbc.sql("SELECT a.id, a.file_id, a.file_name, a.actor_id, p.display_name AS actor_name, a.action, a.created_at FROM file_activity a LEFT JOIN user_profiles p ON p.user_id = a.actor_id WHERE "
                + condition + " ORDER BY a.id DESC LIMIT 100").param(id).query(ActivityView.class).list();
    }
}
