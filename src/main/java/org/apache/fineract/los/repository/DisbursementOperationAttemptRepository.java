/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.fineract.los.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.fineract.los.domain.DisbursementOperationAttempt;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.RepositoryDefinition;

/** Tenant-scoped access to immutable attempt identities. */
@RepositoryDefinition(domainClass = DisbursementOperationAttempt.class, idClass = UUID.class)
public interface DisbursementOperationAttemptRepository
    extends Repository<DisbursementOperationAttempt, UUID> {

  <S extends DisbursementOperationAttempt> S save(S attempt);

  <S extends DisbursementOperationAttempt> S saveAndFlush(S attempt);

  Optional<DisbursementOperationAttempt> findByAttemptIdAndOperationIdAndTenantId(
      UUID attemptId, UUID operationId, String tenantId);

  List<DisbursementOperationAttempt> findAllByOperationIdAndTenantIdOrderByAttemptNumberAsc(
      UUID operationId, String tenantId);
}
