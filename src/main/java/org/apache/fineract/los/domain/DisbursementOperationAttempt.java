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

package org.apache.fineract.los.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.fineract.los.domain.enums.DisbursementLeaseMode;
import org.apache.fineract.los.domain.enums.DisbursementOperationStep;

/** Immutable identity and scope for one execution or reconciliation attempt. */
@Entity
@Table(name = "fineract_disbursement_operation_attempt")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DisbursementOperationAttempt {

  @Id
  @Column(name = "attempt_id", nullable = false, updatable = false)
  private UUID attemptId;

  @Column(name = "operation_id", nullable = false, updatable = false)
  private UUID operationId;

  @Column(name = "tenant_id", nullable = false, length = 100, updatable = false)
  private String tenantId;

  @Enumerated(EnumType.STRING)
  @Column(name = "step", nullable = false, length = 40, updatable = false)
  private DisbursementOperationStep step;

  @Column(name = "attempt_number", nullable = false, updatable = false)
  private int attemptNumber;

  @Column(name = "fencing_token", nullable = false, updatable = false)
  private long fencingToken;

  @Enumerated(EnumType.STRING)
  @Column(name = "lease_mode", nullable = false, length = 30, updatable = false)
  private DisbursementLeaseMode leaseMode;

  @Column(name = "started_at", nullable = false, updatable = false)
  private Instant startedAt;

  public static DisbursementOperationAttempt start(
      final UUID operationId,
      final String tenantId,
      final DisbursementOperationStep step,
      final int attemptNumber,
      final long fencingToken,
      final DisbursementLeaseMode leaseMode) {
    if (operationId == null || tenantId == null || tenantId.isBlank() || step == null) {
      throw new IllegalArgumentException("Operation, tenant, and step are required");
    }
    if (attemptNumber < 1 || fencingToken < 0 || leaseMode == null) {
      throw new IllegalArgumentException(
          "Attempt number, fencing token, and lease mode are invalid");
    }
    final DisbursementOperationAttempt attempt = new DisbursementOperationAttempt();
    attempt.attemptId = UUID.randomUUID();
    attempt.operationId = operationId;
    attempt.tenantId = tenantId;
    attempt.step = step;
    attempt.attemptNumber = attemptNumber;
    attempt.fencingToken = fencingToken;
    attempt.leaseMode = leaseMode;
    return attempt;
  }

  @PrePersist
  void onCreate() {
    if (startedAt == null) {
      startedAt = Instant.now();
    }
  }
}
