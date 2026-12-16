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

Feature: Tenant identity and production configuration

  Scenario: Customer identity from tenant A cannot read an application in tenant B
    Given an application with applicant client 777 exists in tenant "tenant-b"
    When a tenant "tenant-a" customer with client 777 reads the application
    Then the request is denied with HTTP status 404

  Scenario: A missing tenant header is bound from the authenticated customer identity
    Given an application with applicant client 777 exists in tenant "tenant-a"
    When a tenant "tenant-a" customer with client 777 reads the application without a tenant header
    Then the request succeeds with HTTP status 200

  Scenario: Staff identity from tenant A reads tenant A data without a tenant header
    Given an application with applicant client 777 exists in tenant "tenant-a"
    When a tenant "tenant-a" loan officer reads the application without a tenant header
    Then the request succeeds with HTTP status 200

  Scenario: A customer cannot spoof tenant B in the request header
    Given an application with applicant client 777 exists in tenant "tenant-b"
    When a tenant "tenant-a" customer with client 777 reads the application using tenant header "tenant-b"
    Then the request is denied with HTTP status 403

  Scenario: Staff identity from tenant A cannot approve an application in tenant B
    Given an application with applicant client 777 exists in tenant "tenant-b"
    When a tenant "tenant-a" loan officer attempts to approve the application
    Then the request is denied with HTTP status 404
    And the application remains DRAFT

  Scenario: Administrator from tenant A cannot list tenant B staff
    When an administrator for tenant "tenant-a" requests staff for tenant "tenant-b"
    Then the request is denied with HTTP status 403

  Scenario: Administrator from tenant A cannot register a customer in tenant B
    When an administrator for tenant "tenant-a" registers a customer for tenant "tenant-b"
    Then the request is denied with HTTP status 403

  Scenario: Production configuration fails when required secrets are missing
    When the production configuration validator runs without required settings
    Then startup validation fails with a missing configuration error
