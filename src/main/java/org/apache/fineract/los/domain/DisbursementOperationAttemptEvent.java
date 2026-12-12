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
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.fineract.los.domain.enums.DisbursementAttemptState;
import org.apache.fineract.los.domain.enums.DisbursementErrorClassification;
import org.apache.fineract.los.domain.enums.DisbursementOperationStep;

/** Append-only start or outcome event for a single immutable attempt identity. */
@Entity
@Table(name = "fineract_disbursement_operation_attempt_event")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DisbursementOperationAttemptEvent {

  @Id
  @Column(name = "event_id", nullable = false, updatable = false)
  private UUID eventId;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "attempt_id", nullable = false, updatable = false)
  private DisbursementOperationAttempt attempt;

  @Column(name = "operation_id", nullable = false, updatable = false)
  private UUID operationId;

  @Column(name = "tenant_id", nullable = false, length = 100, updatable = false)
  private String tenantId;

  @Enumerated(EnumType.STRING)
  @Column(name = "step", nullable = false, length = 40, updatable = false)
  private DisbursementOperationStep step;

  @Column(name = "event_sequence", nullable = false, updatable = false)
  private int eventSequence;

  @Enumerated(EnumType.STRING)
  @Column(name = "attempt_state", nullable = false, length = 40, updatable = false)
  private DisbursementAttemptState attemptState;

  @Column(name = "occurred_at", nullable = false, updatable = false)
  private Instant occurredAt;

  @Column(name = "http_status", updatable = false)
  private Integer httpStatus;

  @Column(name = "error_classification", length = 80, updatable = false)
  @Enumerated(EnumType.STRING)
  private DisbursementErrorClassification errorClassification;

  @Column(name = "upstream_error_code", length = 120, updatable = false)
  private String upstreamErrorCode;

  @Column(name = "correlation_id", length = 100, updatable = false)
  private String correlationId;

  @Column(name = "remote_loan_id", updatable = false)
  private Long remoteLoanId;

  @Column(name = "remote_transaction_id", updatable = false)
  private Long remoteTransactionId;

  @Column(name = "request_sha256", length = 64, updatable = false)
  private String requestSha256;

  public static DisbursementOperationAttemptEvent start(
      final DisbursementOperationAttempt attempt) {
    return start(attempt, null);
  }

  public static DisbursementOperationAttemptEvent start(
      final DisbursementOperationAttempt attempt, final String requestSha256) {
    if (requestSha256 != null && !requestSha256.matches("[a-f0-9]{64}")) {
      throw new IllegalArgumentException("Request hash must be lowercase SHA-256 hex");
    }
    final DisbursementOperationAttemptEvent event =
        event(attempt, 1, DisbursementAttemptState.STARTED, null, null, null, null, null);
    event.requestSha256 = requestSha256;
    return event;
  }

  public static DisbursementOperationAttemptEvent outcome(
      final DisbursementOperationAttempt attempt,
      final DisbursementAttemptState outcome,
      final Integer httpStatus,
      final DisbursementErrorClassification errorClassification,
      final String correlationId,
      final Long remoteLoanId,
      final Long remoteTransactionId) {
    return outcome(
        attempt,
        outcome,
        httpStatus,
        errorClassification,
        null,
        correlationId,
        remoteLoanId,
        remoteTransactionId);
  }

  public static DisbursementOperationAttemptEvent outcome(
      final DisbursementOperationAttempt attempt,
      final DisbursementAttemptState outcome,
      final Integer httpStatus,
      final DisbursementErrorClassification errorClassification,
      final String upstreamErrorCode,
      final String correlationId,
      final Long remoteLoanId,
      final Long remoteTransactionId) {
    if (outcome == null || outcome == DisbursementAttemptState.STARTED) {
      throw new IllegalArgumentException("An outcome event requires a terminal attempt state");
    }
    if (upstreamErrorCode != null && !upstreamErrorCode.matches("[A-Za-z0-9_.:-]{1,120}")) {
      throw new IllegalArgumentException("Upstream error code contains unsupported characters");
    }
    final DisbursementOperationAttemptEvent event =
        event(
            attempt,
            2,
            outcome,
            httpStatus,
            errorClassification,
            correlationId,
            remoteLoanId,
            remoteTransactionId);
    event.upstreamErrorCode = upstreamErrorCode;
    return event;
  }

  private static DisbursementOperationAttemptEvent event(
      final DisbursementOperationAttempt attempt,
      final int sequence,
      final DisbursementAttemptState state,
      final Integer httpStatus,
      final DisbursementErrorClassification errorClassification,
      final String correlationId,
      final Long remoteLoanId,
      final Long remoteTransactionId) {
    if (attempt == null) {
      throw new IllegalArgumentException("Attempt is required");
    }
    if (correlationId != null && !correlationId.matches("[A-Za-z0-9._:-]{1,100}")) {
      throw new IllegalArgumentException("Correlation ID contains unsupported characters");
    }
    final DisbursementOperationAttemptEvent event = new DisbursementOperationAttemptEvent();
    event.eventId = UUID.randomUUID();
    event.attempt = attempt;
    event.operationId = attempt.getOperationId();
    event.tenantId = attempt.getTenantId();
    event.step = attempt.getStep();
    event.eventSequence = sequence;
    event.attemptState = state;
    event.httpStatus = httpStatus;
    event.errorClassification = errorClassification;
    event.correlationId = correlationId;
    event.remoteLoanId = remoteLoanId;
    event.remoteTransactionId = remoteTransactionId;
    return event;
  }

  @PrePersist
  void onCreate() {
    if (occurredAt == null) {
      occurredAt = Instant.now();
    }
  }
}
