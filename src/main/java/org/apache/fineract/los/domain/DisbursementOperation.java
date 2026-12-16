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
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.fineract.los.domain.enums.DisbursementLeaseMode;
import org.apache.fineract.los.domain.enums.DisbursementOperationState;
import org.apache.fineract.los.domain.enums.DisbursementOperationStep;

/** Durable coordination record for one disbursement lifecycle in one tenant. */
@Entity
@Table(name = "fineract_disbursement_operation")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DisbursementOperation {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "tenant_id", nullable = false, length = 100, updatable = false)
  private String tenantId;

  @Column(name = "loan_application_id", nullable = false, updatable = false)
  private Long loanApplicationId;

  @Column(name = "application_ref", nullable = false, length = 50, updatable = false)
  private String applicationRef;

  @Column(name = "external_reference", nullable = false, length = 100, updatable = false)
  private String externalReference;

  @Column(name = "disbursement_transaction_external_id", length = 100, updatable = false)
  private String disbursementTransactionExternalId;

  @Enumerated(EnumType.STRING)
  @Column(name = "operation_state", nullable = false, length = 40)
  private DisbursementOperationState operationState;

  @Enumerated(EnumType.STRING)
  @Column(name = "current_step", nullable = false, length = 40)
  private DisbursementOperationStep currentStep;

  @Column(name = "fineract_loan_id")
  private Long fineractLoanId;

  @Column(name = "validated_terms_snapshot", length = 12000)
  private String validatedTermsSnapshot;

  @Column(name = "request_sha256", length = 64)
  private String requestSha256;

  @Column(name = "lease_owner")
  private UUID leaseOwner;

  @Column(name = "lease_until")
  private Instant leaseUntil;

  @Enumerated(EnumType.STRING)
  @Column(name = "lease_mode", length = 30)
  private DisbursementLeaseMode leaseMode;

  @Column(name = "fencing_token", nullable = false)
  private long fencingToken;

  @Version
  @Column(name = "version", nullable = false)
  private long version;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "completed_at")
  private Instant completedAt;

  @Column(name = "operator_action_required_at")
  private Instant operatorActionRequiredAt;

  /** Creates an operation with immutable identity and a stable external reference. */
  public static DisbursementOperation start(
      final String tenantId, final Long loanApplicationId, final String applicationRef) {
    if (tenantId == null || tenantId.isBlank()) {
      throw new IllegalArgumentException("tenantId is required");
    }
    if (loanApplicationId == null) {
      throw new IllegalArgumentException("loanApplicationId is required");
    }
    if (applicationRef == null || applicationRef.isBlank()) {
      throw new IllegalArgumentException("applicationRef is required");
    }
    final DisbursementOperation operation = new DisbursementOperation();
    operation.id = UUID.randomUUID();
    operation.tenantId = tenantId;
    operation.loanApplicationId = loanApplicationId;
    operation.applicationRef = applicationRef;
    operation.externalReference = "LOS-" + operation.id;
    operation.disbursementTransactionExternalId = "LOS-DISB-" + operation.id;
    operation.operationState = DisbursementOperationState.READY;
    operation.currentStep = DisbursementOperationStep.VALIDATE_PRODUCT;
    return operation;
  }

  @PrePersist
  void onCreate() {
    if (id == null || externalReference == null) {
      throw new IllegalStateException("Operation identity must be assigned before persistence");
    }
    final Instant now = Instant.now();
    if (createdAt == null) {
      createdAt = now;
    }
    updatedAt = now;
  }

  @PreUpdate
  void onUpdate() {
    updatedAt = Instant.now();
  }
}
