package com.mchan.authorization.service.authorization.components;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists ledger policies for authenticated service handlers. Callers are
 * responsible for verifying identity, operation ownership and authority.
 */
@Component
public class LedgerApplicationPolicies {
    /** The two independently managed policy effects. */
    public enum Effect { ALLOW, DENY }

    /** The outcome of a catalog publication. */
    public enum Publication { PUBLISHED, ENDPOINT_NOT_FOUND, CONFLICT }

    /** The outcome of an audited policy update. */
    public enum Update { APPLIED, REPLAYED, CONFLICT }

    /** A policy target scoped to the exact application, operation and ledger. */
    public record Target(int applicationId, String operationId, String ledgerId) {}

    /** Authenticated service and human principal that authorized the change. */
    public record Administrator(int serviceId, String issuer, String subject) {}

    /** The payload bound to an administrator's idempotency key. */
    public record Change(Target target, Effect effect, boolean enabled) {}

    private final JdbcTemplate jdbc;

    /** Creates a policy store using the application database. */
    public LedgerApplicationPolicies(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Publishes an operation using the existing OAuth capability for the same
     * recipient, action and gRPC path. Publication does not grant access.
     */
    @Transactional
    public Publication publish(int serviceId, String operationId, String rpcPath) {
        var endpointIds = jdbc.queryForList("""
            SELECT endpoint_id
              FROM auth_db.application_endpoints
             WHERE application_id = ? AND action = ? AND path = ?
               AND http_method = 'POST' AND is_active
            """, Integer.class, serviceId, operationId, rpcPath);
        if (endpointIds.isEmpty()) {
            var existing = jdbc.queryForList("""
                SELECT operation.application_id = ? AND endpoint.path = ?
                  FROM auth_db.published_ledger_operations operation
                  JOIN auth_db.application_endpoints endpoint ON endpoint.endpoint_id = operation.endpoint_id
                 WHERE operation.operation_id = ?
                """, Boolean.class, serviceId, rpcPath, operationId);
            if (existing.isEmpty()) {
                return Publication.ENDPOINT_NOT_FOUND;
            }
            return existing.getFirst() ? Publication.PUBLISHED : Publication.CONFLICT;
        }
        int endpointId = endpointIds.getFirst();
        jdbc.update("""
            INSERT INTO auth_db.published_ledger_operations(operation_id, application_id, endpoint_id)
            VALUES (?, ?, ?)
            ON CONFLICT DO NOTHING
            """, operationId, serviceId, endpointId);
        Boolean matches = jdbc.queryForObject("""
            SELECT EXISTS (
                SELECT 1 FROM auth_db.published_ledger_operations
                 WHERE operation_id = ? AND application_id = ? AND endpoint_id = ?
            )
            """, Boolean.class, operationId, serviceId, endpointId);
        return Boolean.TRUE.equals(matches) ? Publication.PUBLISHED : Publication.CONFLICT;
    }

    /**
     * Commits the audit receipt and policy change together. A concurrent
     * retry waits for the original receipt transaction before comparing input.
     */
    @Transactional
    public Update set(Administrator administrator, String requestId, Change change) {
        Target target = change.target();
        int inserted = jdbc.update("""
            INSERT INTO auth_db.ledger_application_policy_changes(
                administrator_service_id, actor_issuer, actor_subject, request_id,
                application_id, operation_id, ledger_id, effect, enabled
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (administrator_service_id, actor_issuer, actor_subject, request_id) DO NOTHING
            """, administrator.serviceId(), administrator.issuer(), administrator.subject(), requestId,
            target.applicationId(), target.operationId(), target.ledgerId(), change.effect().name(), change.enabled());
        if (inserted == 0) {
            Change stored = jdbc.queryForObject("""
                SELECT application_id, operation_id, ledger_id, effect, enabled
                  FROM auth_db.ledger_application_policy_changes
                 WHERE administrator_service_id = ? AND actor_issuer = ?
                   AND actor_subject = ? AND request_id = ?
                """, (row, index) -> new Change(
                    new Target(row.getInt("application_id"), row.getString("operation_id"), row.getString("ledger_id")),
                    Effect.valueOf(row.getString("effect")), row.getBoolean("enabled")),
                administrator.serviceId(), administrator.issuer(), administrator.subject(), requestId);
            return change.equals(stored) ? Update.REPLAYED : Update.CONFLICT;
        }
        jdbc.update("""
            INSERT INTO auth_db.ledger_application_policy(application_id, operation_id, ledger_id, effect, enabled)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (application_id, operation_id, ledger_id, effect)
            DO UPDATE SET enabled = EXCLUDED.enabled
            """, target.applicationId(), target.operationId(), target.ledgerId(), change.effect().name(), change.enabled());
        return Update.APPLIED;
    }

    /** Checks exact policy using the recipient and endpoint from verified token metadata. */
    public boolean allows(int serviceId, int permittedEndpointId, Target target) {
        Boolean allowed = jdbc.queryForObject("""
            SELECT count(*) FILTER (WHERE policy.effect = 'ALLOW') = 1
               AND count(*) FILTER (WHERE policy.effect = 'DENY') = 0
              FROM auth_db.ledger_application_policy policy
              JOIN auth_db.published_ledger_operations operation USING (operation_id)
              JOIN auth_db.application_endpoints endpoint
                ON endpoint.application_id = operation.application_id AND endpoint.endpoint_id = operation.endpoint_id
             WHERE operation.application_id = ? AND operation.endpoint_id = ?
               AND endpoint.is_active
               AND policy.application_id = ? AND policy.operation_id = ?
               AND policy.ledger_id = ? AND policy.enabled
            """, Boolean.class, serviceId, permittedEndpointId,
            target.applicationId(), target.operationId(), target.ledgerId());
        return Boolean.TRUE.equals(allowed);
    }
}
