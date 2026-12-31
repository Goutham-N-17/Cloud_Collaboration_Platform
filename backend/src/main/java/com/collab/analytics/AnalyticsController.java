package com.collab.analytics;

import com.collab.jobs.JobService;
import com.collab.security.CurrentUser;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Numbers for the dashboard, always limited to the workspaces of the user. */
@RestController
@RequestMapping("/api/v1")
public class AnalyticsController {
    private static final String MINE = "(SELECT workspace_id FROM workspace_members WHERE user_id = :user)";

    private final JdbcClient jdbc;
    private final JobService jobs;

    public AnalyticsController(JdbcClient jdbc, JobService jobs) {
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    public record WorkspaceUsage(UUID workspaceId, String name, String type, long usedBytes, long reservedBytes, long limitBytes, long files, long retainedVersionBytes) { }

    public record TypeUsage(String category, long files, long bytes) { }

    public record Storage(List<WorkspaceUsage> workspaces, List<TypeUsage> types, long sharedFiles) { }

    public record Day(LocalDate day, long uploads, long downloads) { }

    public record JobCount(String jobType, String status, long count) { }

    public record Jobs(List<JobCount> counts, List<JobService.JobView> recent) { }

    public record CallCount(String status, long count, long connectedSeconds) { }

    @GetMapping("/analytics/storage")
    public Storage storage(@CurrentUser UUID user) {
        List<WorkspaceUsage> workspaces = jdbc.sql("""
                SELECT w.id AS workspace_id, w.name, w.type, q.used_bytes, q.reserved_bytes, q.limit_bytes,
                       (SELECT count(*) FROM file_entries f WHERE f.workspace_id = w.id AND f.type = 'FILE' AND f.deleted_at IS NULL) AS files,
                       (SELECT coalesce(sum(v.charged_bytes), 0) FROM file_versions v JOIN file_entries f ON f.id = v.file_id
                        WHERE f.workspace_id = w.id AND v.id IS DISTINCT FROM f.current_version_id)::bigint AS retained_version_bytes
                FROM workspaces w JOIN storage_quotas q ON q.workspace_id = w.id WHERE w.id IN\s""" + MINE + " ORDER BY w.type, lower(w.name)")
                .param("user", user).query(WorkspaceUsage.class).list();
        List<TypeUsage> types = jdbc.sql("""
                SELECT category, count(*) AS files, coalesce(sum(size_bytes), 0)::bigint AS bytes FROM (
                    SELECT size_bytes, CASE WHEN content_type LIKE 'image/%' THEN 'Images' WHEN content_type LIKE 'video/%' THEN 'Video' WHEN content_type LIKE 'audio/%' THEN 'Audio'
                        WHEN content_type LIKE 'text/%' OR content_type = 'application/pdf' OR content_type LIKE '%document%' OR content_type LIKE '%word%' THEN 'Documents' ELSE 'Other' END AS category
                    FROM file_entries WHERE type = 'FILE' AND deleted_at IS NULL AND workspace_id IN\s""" + MINE + ") t GROUP BY category ORDER BY bytes DESC")
                .param("user", user).query(TypeUsage.class).list();
        Long shared = jdbc.sql("SELECT count(*) FROM file_entries f WHERE f.deleted_at IS NULL AND f.workspace_id IN " + MINE
                + " AND (EXISTS (SELECT 1 FROM file_permissions p WHERE p.file_id = f.id) OR EXISTS (SELECT 1 FROM share_links l WHERE l.file_id = f.id AND l.revoked_at IS NULL AND l.expires_at > now()))")
                .param("user", user).query(Long.class).single();
        return new Storage(workspaces, types, shared);
    }

    /** The last 14 days, including days without any activity. */
    @GetMapping("/analytics/activity")
    public List<Day> activity(@CurrentUser UUID user) {
        return jdbc.sql("""
                SELECT d::date AS day, count(a.id) FILTER (WHERE a.action IN ('UPLOADED', 'NEW_VERSION')) AS uploads, count(a.id) FILTER (WHERE a.action = 'DOWNLOADED') AS downloads
                FROM generate_series((now() AT TIME ZONE 'UTC')::date - 13, (now() AT TIME ZONE 'UTC')::date, interval '1 day') d
                LEFT JOIN file_activity a ON (a.created_at AT TIME ZONE 'UTC')::date = d::date AND a.workspace_id IN\s""" + MINE + " GROUP BY d ORDER BY d")
                .param("user", user).query(Day.class).list();
    }

    @GetMapping("/analytics/jobs")
    public Jobs jobs(@CurrentUser UUID user) {
        List<JobCount> counts = jdbc.sql("SELECT job_type, status, count(*) AS count FROM background_job_refs WHERE workspace_id IN " + MINE + " GROUP BY job_type, status ORDER BY job_type, status")
                .param("user", user).query(JobCount.class).list();
        return new Jobs(counts, jobs.visibleTo(user));
    }

    @GetMapping("/analytics/calls")
    public List<CallCount> calls(@CurrentUser UUID user) {
        return jdbc.sql("SELECT status, count(*) AS count, coalesce(sum(extract(epoch FROM ended_at - connected_at)), 0)::bigint AS connected_seconds FROM calls WHERE caller_id = :user OR receiver_id = :user GROUP BY status ORDER BY status")
                .param("user", user).query(CallCount.class).list();
    }

    @GetMapping("/jobs/{id}")
    public JobService.JobView job(@CurrentUser UUID user, @PathVariable UUID id) { return jobs.view(user, id); }
}
