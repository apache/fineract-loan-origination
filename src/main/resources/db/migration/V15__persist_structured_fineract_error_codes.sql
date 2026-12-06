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

ALTER TABLE fineract_disbursement_operation_attempt_event
    ADD COLUMN upstream_error_code VARCHAR(120);

ALTER TABLE fineract_disbursement_operation_attempt_event
    ADD CONSTRAINT ck_disbursement_attempt_event_upstream_error_code
        CHECK (upstream_error_code IS NULL OR upstream_error_code ~ '^[A-Za-z0-9_.:-]{1,120}$');

ALTER TABLE fineract_disbursement_operation_attempt_event
    DROP CONSTRAINT ck_disbursement_attempt_error_classification;

ALTER TABLE fineract_disbursement_operation_attempt_event
    ADD CONSTRAINT ck_disbursement_attempt_error_classification CHECK
        (error_classification IS NULL OR error_classification IN (
            'CONNECTION_FAILURE', 'TLS_FAILURE', 'TIMEOUT', 'UPSTREAM_VALIDATION', 'DOMAIN_RULE',
            'INVALID_STATE', 'DUPLICATE_EXTERNAL_ID', 'AUTHENTICATION', 'AUTHORIZATION',
            'TENANT_CONFIGURATION', 'NOT_FOUND', 'CONFLICT', 'RATE_LIMITED',
            'UPSTREAM_SERVER_ERROR', 'INVALID_RESPONSE', 'UNKNOWN'));
