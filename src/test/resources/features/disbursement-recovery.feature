# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements. See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership. The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License. You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on
# an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied. See the License for the
# specific language governing permissions and limitations
# under the License.

Feature: Safe loan disbursement and reconciliation

  Scenario: Same-tenant approved application is disbursed after remote transaction verification
    Given an approved loan application for tenant "tenant-a" with expected disbursement date "2026-12-20"
    When the disbursement bridge runs for the application
    Then the application is DISBURSED with actual disbursement date "2026-12-20"
    And each Fineract financial POST was made exactly once

  Scenario Outline: A timeout after a financial POST is reconciled without repeating that POST
    Given an approved loan application for tenant "tenant-a" with expected disbursement date "2026-12-20"
    And the mock Fineract response times out after <step>
    When the disbursement bridge is retried after the uncertain outcome
    Then the application is DISBURSED with actual disbursement date "2026-12-20"
    And each Fineract financial POST was made exactly once

    Examples:
      | step         |
      | loan         |
      | approval     |
      | disbursement |

  Scenario Outline: Ambiguous or reversed transaction evidence blocks the DISBURSED transition
    Given an approved loan application for tenant "tenant-a" with expected disbursement date "2026-12-20"
    And the mock Fineract transaction evidence is <evidence>
    When the disbursement bridge runs for the application
    Then the application remains APPROVED without an actual disbursement date
    And the disbursement operation requires operator action

    Examples:
      | evidence        |
      | missing         |
      | duplicate       |
      | amount-mismatched|
      | loan-mismatched |
      | reversed        |
