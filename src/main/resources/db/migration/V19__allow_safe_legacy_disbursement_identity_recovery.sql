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

-- Historical null identities are intentionally retained. Application recovery may assign the
-- deterministic identity only under a live, fenced lease before disbursement. The lease may be
-- an initial execution lease (before any financial operation) or a read-only recovery lease.
CREATE OR REPLACE FUNCTION reject_disbursement_transaction_external_id_change()
RETURNS trigger AS $$
BEGIN
    IF OLD.disbursement_transaction_external_id
       IS DISTINCT FROM NEW.disbursement_transaction_external_id THEN
        IF OLD.disbursement_transaction_external_id IS NULL
           AND NEW.disbursement_transaction_external_id = 'LOS-DISB-' || OLD.id::text
           AND ((NEW.operation_state = 'RECOVERY_REQUIRED'
                 AND NEW.lease_mode = 'RECONCILE_ONLY')
                OR (NEW.operation_state = 'IN_PROGRESS'
                    AND NEW.lease_mode = 'EXECUTE_STEP'))
           AND NEW.lease_owner IS NOT NULL
           AND NEW.lease_until > clock_timestamp()
           AND NEW.current_step IN ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN')
           AND NEW.fencing_token > 0 THEN
            RETURN NEW;
        END IF;
        RAISE EXCEPTION 'disbursement transaction external ID is immutable';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
