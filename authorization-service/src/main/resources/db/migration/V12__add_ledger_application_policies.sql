CREATE TABLE auth_db.published_ledger_operations (
    operation_id varchar(64) PRIMARY KEY,
    application_id integer NOT NULL,
    endpoint_id integer NOT NULL UNIQUE,
    FOREIGN KEY (application_id, endpoint_id)
        REFERENCES auth_db.application_endpoints(application_id, endpoint_id)
);

CREATE TABLE auth_db.ledger_application_policy (
    application_id integer NOT NULL REFERENCES auth_db.applications(application_id),
    operation_id varchar(64) NOT NULL REFERENCES auth_db.published_ledger_operations(operation_id),
    ledger_id varchar(255) NOT NULL CHECK (length(ledger_id) > 0),
    effect varchar(5) NOT NULL CHECK (effect IN ('ALLOW', 'DENY')),
    enabled boolean NOT NULL,
    PRIMARY KEY (application_id, operation_id, ledger_id, effect)
);

-- Receipts double as an audit trail. Retain the full payload so that reusing a
-- key with different input cannot modify policy or silently replay a result.
CREATE TABLE auth_db.ledger_application_policy_changes (
    administrator_service_id integer NOT NULL REFERENCES auth_db.applications(application_id),
    actor_issuer varchar(512) NOT NULL CHECK (length(actor_issuer) > 0),
    actor_subject varchar(255) NOT NULL CHECK (length(actor_subject) > 0),
    request_id varchar(255) NOT NULL CHECK (length(request_id) > 0),
    application_id integer NOT NULL REFERENCES auth_db.applications(application_id),
    operation_id varchar(64) NOT NULL REFERENCES auth_db.published_ledger_operations(operation_id),
    ledger_id varchar(255) NOT NULL CHECK (length(ledger_id) > 0),
    effect varchar(5) NOT NULL CHECK (effect IN ('ALLOW', 'DENY')),
    enabled boolean NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (administrator_service_id, actor_issuer, actor_subject, request_id)
);
