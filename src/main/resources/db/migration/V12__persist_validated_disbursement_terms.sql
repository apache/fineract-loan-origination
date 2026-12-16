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

ALTER TABLE fineract_disbursement_operation
    ADD COLUMN validated_terms_snapshot VARCHAR(12000),
    ADD COLUMN request_sha256 VARCHAR(64),
    ADD CONSTRAINT ck_disbursement_operation_snapshot_hash
        CHECK ((validated_terms_snapshot IS NULL) = (request_sha256 IS NULL));

ALTER TABLE fineract_disbursement_operation_attempt_event
    ADD COLUMN request_sha256 VARCHAR(64),
    ADD CONSTRAINT ck_disbursement_attempt_event_request_hash
        CHECK (request_sha256 IS NULL OR request_sha256 ~ '^[a-f0-9]{64}$');

CREATE OR REPLACE FUNCTION validate_disbursement_attempt_event()
RETURNS trigger AS $$
DECLARE
    v_started_at TIMESTAMPTZ;
    v_attempt_step VARCHAR(40);
    v_lease_mode VARCHAR(30);
BEGIN
    SELECT started_at, step, lease_mode
      INTO v_started_at, v_attempt_step, v_lease_mode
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
    IF NEW.event_sequence = 1 AND v_lease_mode = 'EXECUTE_STEP'
       AND v_attempt_step IN ('CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN')
       AND NEW.request_sha256 IS NULL THEN
        RAISE EXCEPTION 'financial execution intent requires a request hash';
    END IF;
    IF NEW.event_sequence = 2 AND NEW.request_sha256 IS NOT NULL THEN
        RAISE EXCEPTION 'request hash belongs only to the STARTED intent event';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
