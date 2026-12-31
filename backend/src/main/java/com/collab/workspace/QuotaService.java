package com.collab.workspace;

import com.collab.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Storage accounting. Each method is one conditional UPDATE, so PostgreSQL's row lock decides
 * between competing uploads and the limit can never be passed.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class QuotaService {
    private final JdbcClient jdbc;

    public QuotaService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Holds bytes for an upload that is about to start. */
    public void reserve(UUID workspace, long bytes) {
        require(jdbc.sql("UPDATE storage_quotas SET reserved_bytes = reserved_bytes + :b WHERE workspace_id = :w AND used_bytes + reserved_bytes + :b <= limit_bytes")
                .param("b", bytes).param("w", workspace).update());
    }

    /** Turns a reservation into used bytes. */
    public void commit(UUID workspace, long bytes) {
        jdbc.sql("UPDATE storage_quotas SET reserved_bytes = reserved_bytes - :b, used_bytes = used_bytes + :b WHERE workspace_id = :w")
                .param("b", bytes).param("w", workspace).update();
    }

    public void release(UUID workspace, long bytes) {
        jdbc.sql("UPDATE storage_quotas SET reserved_bytes = reserved_bytes - :b WHERE workspace_id = :w").param("b", bytes).param("w", workspace).update();
    }

    /** Charges bytes that need no upload, such as a copy or a restored version. */
    public void charge(UUID workspace, long bytes) {
        require(jdbc.sql("UPDATE storage_quotas SET used_bytes = used_bytes + :b WHERE workspace_id = :w AND used_bytes + reserved_bytes + :b <= limit_bytes")
                .param("b", bytes).param("w", workspace).update());
    }

    public void refund(UUID workspace, long bytes) {
        jdbc.sql("UPDATE storage_quotas SET used_bytes = used_bytes - :b WHERE workspace_id = :w").param("b", bytes).param("w", workspace).update();
    }

    private static void require(int updated) {
        if (updated == 0) {
            throw ApiException.conflict("QUOTA_EXCEEDED", "There is not enough storage left in this workspace");
        }
    }
}
