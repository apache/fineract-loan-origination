-- Licensed to the Apache Software Foundation (ASF) under one
-- or more contributor license agreements. See the NOTICE file
-- distributed with this work for additional information
-- regarding copyright ownership. The ASF licenses this file
-- to you under the Apache License, Version 2.0 (the
-- "License"); you may not use this file except in compliance
-- with the License. You may obtain a copy of the License at
--
-- http://www.apache.org/licenses/LICENSE-2.0
--
-- Unless required by applicable law or agreed to in writing,
-- software distributed under the License is distributed on an
-- "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
-- KIND, either express or implied. See the License for the
-- specific language governing permissions and limitations
-- under the License.

ALTER TABLE loan_application
    ADD CONSTRAINT uq_loan_application_id_tenant_ref
        UNIQUE (id, tenant_id, application_ref);

CREATE TABLE fineract_disbursement_operation (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    loan_application_id BIGINT NOT NULL,
    application_ref VARCHAR(50) NOT NULL,
    external_reference VARCHAR(100) NOT NULL,
    operation_state VARCHAR(40) NOT NULL,
    current_step VARCHAR(40) NOT NULL,
    fineract_loan_id BIGINT,
    lease_owner UUID,
    lease_until TIMESTAMPTZ,
    lease_mode VARCHAR(30),
    fencing_token BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    completed_at TIMESTAMPTZ,
    operator_action_required_at TIMESTAMPTZ,
    CONSTRAINT fk_disbursement_operation_application
        FOREIGN KEY (loan_application_id, tenant_id, application_ref)
        REFERENCES loan_application (id, tenant_id, application_ref),
    CONSTRAINT uq_disbursement_operation_tenant_application
        UNIQUE (tenant_id, loan_application_id),
    CONSTRAINT uq_disbursement_operation_id_tenant
        UNIQUE (id, tenant_id),
    CONSTRAINT uq_disbursement_operation_tenant_external_reference
        UNIQUE (tenant_id, external_reference),
    CONSTRAINT uq_disbursement_operation_tenant_fineract_loan_id
        UNIQUE (tenant_id, fineract_loan_id),
    CONSTRAINT ck_disbursement_operation_state CHECK (operation_state IN (
        'READY', 'IN_PROGRESS', 'RECOVERY_REQUIRED', 'OPERATOR_ACTION_REQUIRED', 'COMPLETED', 'FAILED')),
    CONSTRAINT ck_disbursement_operation_step CHECK (current_step IN (
        'VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN', 'VERIFY_DISBURSEMENT')),
    CONSTRAINT ck_disbursement_operation_state_step CHECK (
        (operation_state = 'READY' AND current_step = 'VALIDATE_PRODUCT') OR
        (operation_state = 'IN_PROGRESS' AND current_step IN
            ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN', 'VERIFY_DISBURSEMENT')) OR
        (operation_state = 'RECOVERY_REQUIRED' AND current_step IN
            ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN', 'VERIFY_DISBURSEMENT')) OR
        (operation_state = 'OPERATOR_ACTION_REQUIRED' AND current_step IN
            ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN', 'VERIFY_DISBURSEMENT')) OR
        (operation_state = 'FAILED' AND current_step IN
            ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN', 'VERIFY_DISBURSEMENT')) OR
        (operation_state = 'COMPLETED' AND current_step = 'VERIFY_DISBURSEMENT')),
    CONSTRAINT ck_disbursement_operation_lease CHECK (
        (lease_owner IS NULL AND lease_until IS NULL AND lease_mode IS NULL) OR
        (lease_owner IS NOT NULL AND lease_until IS NOT NULL AND lease_mode IN ('EXECUTE_STEP', 'RECONCILE_ONLY'))),
    CONSTRAINT ck_disbursement_operation_lease_state CHECK (
        (lease_mode IS NULL) OR
        (lease_mode = 'EXECUTE_STEP' AND operation_state = 'IN_PROGRESS') OR
        (lease_mode = 'RECONCILE_ONLY' AND operation_state = 'RECOVERY_REQUIRED')),
    CONSTRAINT ck_disbursement_operation_completion CHECK (
        (operation_state = 'COMPLETED' AND completed_at IS NOT NULL AND lease_owner IS NULL) OR
        (operation_state <> 'COMPLETED' AND completed_at IS NULL)),
    CONSTRAINT ck_disbursement_operation_operator_time CHECK (
        (operation_state = 'OPERATOR_ACTION_REQUIRED' AND operator_action_required_at IS NOT NULL) OR
        (operation_state <> 'OPERATOR_ACTION_REQUIRED' AND operator_action_required_at IS NULL)),
    CONSTRAINT ck_disbursement_operation_fencing_token CHECK (fencing_token >= 0),
    CONSTRAINT ck_disbursement_operation_version CHECK (version >= 0)
);

CREATE INDEX idx_disbursement_operation_recovery
    ON fineract_disbursement_operation (operation_state, lease_until)
    WHERE operation_state IN ('IN_PROGRESS', 'RECOVERY_REQUIRED');
CREATE INDEX idx_disbursement_operation_tenant_created
    ON fineract_disbursement_operation (tenant_id, created_at DESC);

CREATE FUNCTION validate_disbursement_operation_transition()
RETURNS trigger AS $$
BEGIN
    IF NEW.fencing_token < OLD.fencing_token THEN
        RAISE EXCEPTION 'disbursement fencing token cannot decrease';
    END IF;
    IF OLD.operation_state IN ('COMPLETED', 'FAILED', 'OPERATOR_ACTION_REQUIRED')
       AND NEW.operation_state <> OLD.operation_state THEN
        RAISE EXCEPTION 'terminal disbursement operation cannot be reopened';
    END IF;
    IF NEW.operation_state <> OLD.operation_state AND NOT (
        (OLD.operation_state = 'READY' AND NEW.operation_state = 'IN_PROGRESS'
            AND OLD.current_step = 'VALIDATE_PRODUCT' AND NEW.current_step = 'VALIDATE_PRODUCT') OR
        (OLD.operation_state = 'IN_PROGRESS' AND NEW.operation_state IN
            ('RECOVERY_REQUIRED', 'FAILED', 'COMPLETED')) OR
        (OLD.operation_state = 'RECOVERY_REQUIRED' AND NEW.operation_state IN
            ('IN_PROGRESS', 'OPERATOR_ACTION_REQUIRED', 'COMPLETED'))
    ) THEN
        RAISE EXCEPTION 'invalid disbursement operation state transition';
    END IF;
    IF NEW.operation_state = 'COMPLETED' AND
       (OLD.current_step <> 'VERIFY_DISBURSEMENT' OR NEW.current_step <> 'VERIFY_DISBURSEMENT') THEN
        RAISE EXCEPTION 'operation can complete only after disbursement verification';
    END IF;
    IF NEW.current_step <> OLD.current_step AND NOT (
        (OLD.current_step = 'VALIDATE_PRODUCT' AND NEW.current_step = 'CREATE_LOAN') OR
        (OLD.current_step = 'CREATE_LOAN' AND NEW.current_step = 'APPROVE_LOAN') OR
        (OLD.current_step = 'APPROVE_LOAN' AND NEW.current_step = 'DISBURSE_LOAN') OR
        (OLD.current_step = 'DISBURSE_LOAN' AND NEW.current_step = 'VERIFY_DISBURSEMENT')
    ) THEN
        RAISE EXCEPTION 'invalid disbursement operation step transition';
    END IF;
    IF OLD.operation_state = 'RECOVERY_REQUIRED' AND NEW.operation_state = 'IN_PROGRESS'
       AND NEW.current_step = OLD.current_step THEN
        RAISE EXCEPTION 'reconciliation cannot resume an uncertain financial step';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_validate_disbursement_operation_transition
    BEFORE UPDATE ON fineract_disbursement_operation
    FOR EACH ROW EXECUTE FUNCTION validate_disbursement_operation_transition();

CREATE TABLE fineract_disbursement_operation_attempt (
    attempt_id UUID PRIMARY KEY,
    operation_id UUID NOT NULL,
    tenant_id VARCHAR(100) NOT NULL,
    step VARCHAR(40) NOT NULL,
    attempt_number INTEGER NOT NULL,
    fencing_token BIGINT NOT NULL,
    lease_mode VARCHAR(30) NOT NULL,
    started_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT fk_disbursement_attempt_operation FOREIGN KEY (operation_id, tenant_id)
        REFERENCES fineract_disbursement_operation (id, tenant_id),
    CONSTRAINT uq_disbursement_attempt_operation_number UNIQUE (operation_id, attempt_number),
    CONSTRAINT uq_disbursement_attempt_scope UNIQUE (attempt_id, operation_id, tenant_id, step),
    CONSTRAINT ck_disbursement_attempt_number CHECK (attempt_number > 0),
    CONSTRAINT ck_disbursement_attempt_fencing_token CHECK (fencing_token >= 0),
    CONSTRAINT ck_disbursement_attempt_step CHECK (step IN
        ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN', 'VERIFY_DISBURSEMENT')),
    CONSTRAINT ck_disbursement_attempt_mode CHECK (lease_mode IN ('EXECUTE_STEP', 'RECONCILE_ONLY'))
);

CREATE INDEX idx_disbursement_attempt_operation_history
    ON fineract_disbursement_operation_attempt (tenant_id, operation_id, attempt_number);

CREATE TABLE fineract_disbursement_operation_attempt_event (
    event_id UUID PRIMARY KEY,
    attempt_id UUID NOT NULL,
    operation_id UUID NOT NULL,
    tenant_id VARCHAR(100) NOT NULL,
    step VARCHAR(40) NOT NULL,
    event_sequence INTEGER NOT NULL,
    attempt_state VARCHAR(40) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    http_status INTEGER,
    error_classification VARCHAR(80),
    correlation_id VARCHAR(100),
    remote_loan_id BIGINT,
    remote_transaction_id BIGINT,
    CONSTRAINT fk_disbursement_attempt_event_identity
        FOREIGN KEY (attempt_id, operation_id, tenant_id, step)
        REFERENCES fineract_disbursement_operation_attempt (attempt_id, operation_id, tenant_id, step),
    CONSTRAINT uq_disbursement_attempt_event_sequence UNIQUE (attempt_id, event_sequence),
    CONSTRAINT ck_disbursement_attempt_event_sequence CHECK (event_sequence IN (1, 2)),
    CONSTRAINT ck_disbursement_attempt_event_state CHECK (
        (event_sequence = 1 AND attempt_state = 'STARTED') OR
        (event_sequence = 2 AND attempt_state IN ('SUCCEEDED', 'DEFINITIVE_FAILURE', 'OUTCOME_UNKNOWN',
            'RECONCILED_SUCCESS', 'RECONCILED_ABSENT', 'OPERATOR_ACTION_REQUIRED'))),
    CONSTRAINT ck_disbursement_attempt_event_http_status CHECK
        (http_status IS NULL OR http_status BETWEEN 100 AND 599),
    CONSTRAINT ck_disbursement_attempt_error_classification CHECK
        (error_classification IS NULL OR error_classification IN (
            'CONNECTION_FAILURE', 'TLS_FAILURE', 'TIMEOUT', 'UPSTREAM_VALIDATION', 'AUTHENTICATION',
            'AUTHORIZATION', 'TENANT_CONFIGURATION', 'NOT_FOUND', 'CONFLICT', 'RATE_LIMITED',
            'UPSTREAM_SERVER_ERROR', 'INVALID_RESPONSE', 'UNKNOWN')),
    CONSTRAINT ck_disbursement_attempt_correlation_id CHECK
        (correlation_id IS NULL OR correlation_id ~ '^[A-Za-z0-9._:-]{1,100}$')
);

CREATE INDEX idx_disbursement_attempt_event_history
    ON fineract_disbursement_operation_attempt_event (tenant_id, operation_id, attempt_id, event_sequence);
CREATE UNIQUE INDEX uq_disbursement_attempt_single_outcome
    ON fineract_disbursement_operation_attempt_event (attempt_id) WHERE event_sequence = 2;

CREATE FUNCTION validate_disbursement_attempt_event()
RETURNS trigger AS $$
DECLARE
    v_started_at TIMESTAMPTZ;
BEGIN
    SELECT started_at INTO v_started_at
      FROM fineract_disbursement_operation_attempt
     WHERE attempt_id = NEW.attempt_id FOR KEY SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'attempt event references missing attempt';
    END IF;
    IF NEW.occurred_at < v_started_at THEN
        RAISE EXCEPTION 'attempt event time precedes attempt start';
    END IF;
    IF NEW.event_sequence = 2 AND NOT EXISTS (
        SELECT 1 FROM fineract_disbursement_operation_attempt_event
         WHERE attempt_id = NEW.attempt_id AND event_sequence = 1 AND attempt_state = 'STARTED') THEN
        RAISE EXCEPTION 'attempt outcome requires a STARTED event';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_validate_disbursement_attempt_event
    BEFORE INSERT ON fineract_disbursement_operation_attempt_event
    FOR EACH ROW EXECUTE FUNCTION validate_disbursement_attempt_event();

CREATE FUNCTION reject_disbursement_attempt_mutation()
RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'disbursement attempt history is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_disbursement_attempt_no_update_delete
    BEFORE UPDATE OR DELETE ON fineract_disbursement_operation_attempt
    FOR EACH ROW EXECUTE FUNCTION reject_disbursement_attempt_mutation();
CREATE TRIGGER trg_disbursement_attempt_no_truncate
    BEFORE TRUNCATE ON fineract_disbursement_operation_attempt
    FOR EACH STATEMENT EXECUTE FUNCTION reject_disbursement_attempt_mutation();
CREATE TRIGGER trg_disbursement_attempt_event_no_update_delete
    BEFORE UPDATE OR DELETE ON fineract_disbursement_operation_attempt_event
    FOR EACH ROW EXECUTE FUNCTION reject_disbursement_attempt_mutation();
CREATE TRIGGER trg_disbursement_attempt_event_no_truncate
    BEFORE TRUNCATE ON fineract_disbursement_operation_attempt_event
    FOR EACH STATEMENT EXECUTE FUNCTION reject_disbursement_attempt_mutation();
