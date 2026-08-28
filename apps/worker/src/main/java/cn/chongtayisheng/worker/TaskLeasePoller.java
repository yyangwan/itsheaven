package cn.chongtayisheng.worker;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class TaskLeasePoller {
    private static final Logger log = LoggerFactory.getLogger(TaskLeasePoller.class);
    private final NamedParameterJdbcTemplate jdbc;
    private final String workerId;
    private final Duration leaseDuration;
    private final String mediaModerationMode;

    public TaskLeasePoller(
            NamedParameterJdbcTemplate jdbc,
            @Value("${app.worker.id:${HOSTNAME:local-worker}}") String workerId,
            @Value("${app.worker.lease-duration:PT2M}") Duration leaseDuration,
            @Value("${app.worker.media-moderation-mode:local-pass}") String mediaModerationMode) {
        this.jdbc = jdbc;
        this.workerId = workerId;
        this.leaseDuration = leaseDuration;
        this.mediaModerationMode = mediaModerationMode;
    }

    @Scheduled(fixedDelayString = "${app.worker.poll-delay:PT5S}")
    @Transactional
    public void poll() {
        var tasks = jdbc.queryForList("""
                WITH candidates AS (
                    SELECT id
                      FROM async_task
                     WHERE (status IN ('PENDING','RETRY_WAIT')
                            OR (status = 'RUNNING' AND locked_until < now()))
                       AND run_after <= now()
                     ORDER BY run_after, created_at
                     FOR UPDATE SKIP LOCKED
                     LIMIT 10
                )
                UPDATE async_task t
                   SET status = 'RUNNING', locked_by = :workerId,
                       locked_until = now() + CAST(:lease AS interval),
                       attempts = attempts + 1, updated_at = now()
                  FROM candidates c
                 WHERE t.id = c.id
                RETURNING t.id, t.task_type, t.payload ->> 'media_id' AS media_id,
                          t.payload ->> 'entry_id' AS entry_id,
                          t.payload ->> 'message_id' AS message_id,
                          t.payload ->> 'content_version' AS content_version,
                          t.attempts, t.max_attempts
                """, Map.of("workerId", workerId, "lease", leaseDuration.toSeconds() + " seconds"));
        if (!tasks.isEmpty()) {
            log.info("Leased {} asynchronous tasks", tasks.size());
        }
        for (var task : tasks) {
            handle(task);
        }
    }

    private void handle(Map<String, Object> task) {
        var taskId = (UUID) task.get("id");
        try {
            if ("MEDIA_MODERATION_REQUESTED".equals(task.get("task_type"))
                    && "local-pass".equalsIgnoreCase(mediaModerationMode)) {
                var mediaId = UUID.fromString((String) task.get("media_id"));
                var updated = jdbc.update("""
                        UPDATE media_asset
                           SET status = 'READY', moderation_status = 'PASSED',
                               moderation_risk_level = 'L0', moderation_source = 'LOCAL_WORKER',
                               rejection_reason_ciphertext = NULL, moderated_at = now(),
                               updated_at = now(), version = version + 1
                         WHERE id = :mediaId
                           AND status IN ('UPLOADED','PROCESSING','READY')
                        """, Map.of("mediaId", mediaId));
                if (updated != 1) {
                    throw new IllegalStateException("media asset not found or cannot be moderated");
                }
                jdbc.update("""
                        INSERT INTO media_moderation_event (
                            id, media_id, actor_id, source, decision, risk_level,
                            rule_version, created_at)
                        VALUES (
                            :id, :mediaId, NULL, 'LOCAL_WORKER', 'PASSED', 'L0',
                            'local-pass-v1', now())
                        """, Map.of("id", UUID.randomUUID(), "mediaId", mediaId));
                succeed(taskId);
                return;
            }
            if ("MEDIA_OBJECT_DELETE_REQUESTED".equals(task.get("task_type"))) {
                // Local storage has no physical object. A cloud adapter will delete the
                // private-bucket object here and only then acknowledge the task.
                succeed(taskId);
                return;
            }
            if ("MEMORIAL_ENTRY_MODERATION_REQUESTED".equals(task.get("task_type"))
                    && "local-pass".equalsIgnoreCase(mediaModerationMode)) {
                var entryId = UUID.fromString((String) task.get("entry_id"));
                var contentVersion = Integer.parseInt((String) task.get("content_version"));
                jdbc.update("""
                        UPDATE memorial_entry
                           SET moderation_status = 'PASSED', moderation_risk_level = 'L0',
                               rejection_reason_ciphertext = NULL, moderated_at = now(),
                               updated_at = now()
                         WHERE id = :entryId AND version = :contentVersion
                           AND status <> 'DELETED'
                        """, Map.of("entryId", entryId, "contentVersion", contentVersion));
                succeed(taskId);
                return;
            }
            if ("VISITOR_MESSAGE_MODERATION_REQUESTED".equals(task.get("task_type"))
                    && "local-pass".equalsIgnoreCase(mediaModerationMode)) {
                var messageId = UUID.fromString((String) task.get("message_id"));
                var contentVersion = Integer.parseInt((String) task.get("content_version"));
                var updated = jdbc.update("""
                        UPDATE visitor_message
                           SET status = 'PASSED', moderation_risk_level = 'L0',
                               rejection_reason_ciphertext = NULL, moderated_at = now(),
                               updated_at = now()
                         WHERE id = :messageId AND version = :contentVersion
                           AND status = 'PENDING'
                        """, Map.of("messageId", messageId, "contentVersion", contentVersion));
                if (updated == 1) {
                    jdbc.update("""
                            INSERT INTO visitor_message_moderation_event (
                                id, message_id, actor_id, source, decision, risk_level,
                                rule_version, created_at)
                            VALUES (
                                :id, :messageId, NULL, 'LOCAL_WORKER', 'PASSED', 'L0',
                                'local-pass-v1', now())
                            """, Map.of("id", UUID.randomUUID(), "messageId", messageId));
                }
                succeed(taskId);
                return;
            }
            throw new IllegalStateException("unsupported task type or moderation mode: " + task.get("task_type"));
        } catch (Exception exception) {
            retryOrDead(taskId, task, exception);
        }
    }

    private void succeed(UUID taskId) {
        jdbc.update("""
                UPDATE async_task
                   SET status = 'SUCCEEDED', locked_by = NULL, locked_until = NULL,
                       last_error_code = NULL, last_error_message = NULL, updated_at = now()
                 WHERE id = :id AND locked_by = :workerId
                """, Map.of("id", taskId, "workerId", workerId));
    }

    private void retryOrDead(UUID taskId, Map<String, Object> task, Exception exception) {
        var attempts = ((Number) task.get("attempts")).intValue();
        var maxAttempts = ((Number) task.get("max_attempts")).intValue();
        var nextStatus = attempts >= maxAttempts ? "DEAD" : "RETRY_WAIT";
        var message = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
        if (message.length() > 512) {
            message = message.substring(0, 512);
        }
        jdbc.update("""
                UPDATE async_task
                   SET status = :status,
                       run_after = CASE WHEN :status = 'RETRY_WAIT' THEN now() + interval '1 minute' ELSE run_after END,
                       locked_by = NULL, locked_until = NULL,
                       last_error_code = :errorCode, last_error_message = :errorMessage,
                       updated_at = now()
                 WHERE id = :id AND locked_by = :workerId
                """, Map.of(
                "id", taskId,
                "workerId", workerId,
                "status", nextStatus,
                "errorCode", exception.getClass().getSimpleName(),
                "errorMessage", message));
        log.warn("Asynchronous task {} moved to {} after attempt {}: {}", taskId, nextStatus, attempts, message);
    }
}
