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
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.fineract.los.repository;

import java.util.List;
import java.util.UUID;
import org.apache.fineract.los.domain.DisbursementOperationAttemptEvent;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.RepositoryDefinition;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped, append-only access to attempt start and outcome events. */
@RepositoryDefinition(domainClass = DisbursementOperationAttemptEvent.class, idClass = UUID.class)
public interface DisbursementOperationAttemptEventRepository
    extends Repository<DisbursementOperationAttemptEvent, UUID> {

  <S extends DisbursementOperationAttemptEvent> S save(S event);

  <S extends DisbursementOperationAttemptEvent> S saveAndFlush(S event);

  @Query(
      "select event from DisbursementOperationAttemptEvent event "
          + "join event.attempt attempt "
          + "where attempt.operationId = :operationId and attempt.tenantId = :tenantId "
          + "order by attempt.attemptNumber, event.eventSequence")
  List<DisbursementOperationAttemptEvent> findHistory(
      @Param("operationId") UUID operationId, @Param("tenantId") String tenantId);
}
