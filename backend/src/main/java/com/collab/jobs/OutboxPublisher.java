package com.collab.jobs;

import com.collab.common.CollabProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Hands recorded jobs to their executor. An event is leased by moving its due time into the
 * future; if this process dies or the answer is lost, the event becomes due again and is
 * submitted with the same key, which the executor recognizes.
 */
@Component
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int BATCH = 20;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JobService jobs;
    private final JobGateway gateway;
    private final boolean enabled;

    public OutboxPublisher(JdbcClient jdbc, TransactionTemplate tx, JobService jobs, JobGateway gateway, CollabProperties properties, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.jobs = jobs;
        this.gateway = gateway;
        this.enabled = properties.runsWorker();
        metrics.gauge("collab.outbox.pending", this, p -> p.number("SELECT count(*) FROM outbox_events WHERE status = 'PENDING'"));
        metrics.gauge("collab.outbox.oldest.age.seconds", this,
                p -> p.number("SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0) FROM outbox_events WHERE status = 'PENDING'"));
    }

    private record Event(UUID id, UUID aggregateId, int attempts) { }

    @Scheduled(fixedDelayString = "${collab.jobs.poll-interval-ms}")
    public void publish() {
        if (!enabled) {
            return;
        }
        List<Event> events;
        do {
            events = jdbc.sql("""
                    UPDATE outbox_events SET available_at = now() + interval '30 seconds', attempts = attempts + 1 WHERE id IN (
                        SELECT id FROM outbox_events WHERE status = 'PENDING' AND available_at <= now() ORDER BY available_at LIMIT ? FOR UPDATE SKIP LOCKED)
                    RETURNING id, aggregate_id, attempts""").param(BATCH).query(Event.class).list();
            events.forEach(this::publish);
        } while (events.size() == BATCH);
    }

    private void publish(Event event) {
        try {
            JobRef job = jobs.find(event.aggregateId()).orElseThrow();
            String externalId = gateway.submit(job);
            tx.executeWithoutResult(status -> {
                jdbc.sql("UPDATE background_job_refs SET queueforge_job_id = ?, status = 'SUBMITTED', poll_after = now() + interval '500 milliseconds' WHERE id = ? AND status = 'PENDING'")
                        .params(externalId, job.id()).update();
                jdbc.sql("UPDATE outbox_events SET status = 'PUBLISHED', published_at = now(), last_error = NULL WHERE id = ?").param(event.id()).update();
            });
        } catch (RuntimeException e) {
            // Nothing is ever dropped: wait 1, 2, 4 ... at most 60 seconds, with jitter so instances spread out.
            double seconds = Math.min(60, Math.pow(2, Math.min(event.attempts() - 1, 6))) * ThreadLocalRandom.current().nextDouble(0.8, 1.2);
            jdbc.sql("UPDATE outbox_events SET available_at = now() + make_interval(secs => ?), last_error = ? WHERE id = ?")
                    .params(seconds, e.getClass().getSimpleName(), event.id()).update();
            log.warn("Job {} was not submitted (attempt {}): {}", event.aggregateId(), event.attempts(), e.getMessage());
        }
    }

    private double number(String sql) {
        try {
            return jdbc.sql(sql).query(Double.class).single();
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }
}
