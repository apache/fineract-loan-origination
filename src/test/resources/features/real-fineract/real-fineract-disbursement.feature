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

@real-fineract
Feature: LOS integration against an isolated Fineract test tenant

  Scenario: The real REST adapter reconciles a lost successful POST before marking the LOS disbursed
    Given the production adapter reads the configured client, product, and loan templates
    When the LOS submits and approves an application and disbursement begins
    And the configured successful Fineract response is lost and the LOS reconciles it
    Then the LOS is DISBURSED only after the matching remote loan and transaction are verified
    And loan, approval, and disbursement financial POSTs each occurred once
