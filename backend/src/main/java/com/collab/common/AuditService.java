package com.collab.common;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Append-only security history. Runs in the caller's transaction. */
@Service
public class AuditService {
    private final JdbcClient jdbc;

    public AuditService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void record(UUID actor, String action, String resourceType, Object resourceId, String detail) {
        jdbc.sql("INSERT INTO audit_logs (actor_id, action, resource_type, resource_id, detail, created_at) VALUES (?, ?, ?, ?, ?, now())")
                .params(actor, action, resourceType, resourceId == null ? null : resourceId.toString(), detail).update();
    }
}
