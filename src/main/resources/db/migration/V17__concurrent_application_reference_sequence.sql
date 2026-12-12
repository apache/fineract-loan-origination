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

CREATE SEQUENCE loan_application_ref_seq START WITH 1 INCREMENT BY 1;

WITH existing_reference AS (
    SELECT MAX(
        CASE
            WHEN application_ref ~ '^LOS-[0-9]{4}-[0-9]+$'
            THEN split_part(application_ref, '-', 3)::BIGINT
        END
    ) AS last_sequence
    FROM loan_application
)
SELECT setval(
    'loan_application_ref_seq',
    COALESCE(last_sequence, 1),
    last_sequence IS NOT NULL
)
FROM existing_reference;
