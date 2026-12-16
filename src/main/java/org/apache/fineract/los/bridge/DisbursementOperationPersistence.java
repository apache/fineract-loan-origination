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

package org.apache.fineract.los.bridge;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.los.config.CorrelationIdFilter;
import org.apache.fineract.los.domain.DisbursementOperation;
import org.apache.fineract.los.domain.DisbursementOperationAttempt;
import org.apache.fineract.los.domain.DisbursementOperationAttemptEvent;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.DisbursementAttemptState;
import org.apache.fineract.los.domain.enums.DisbursementErrorClassification;
import org.apache.fineract.los.domain.enums.DisbursementLeaseMode;
import org.apache.fineract.los.domain.enums.DisbursementOperationState;
import org.apache.fineract.los.domain.enums.DisbursementOperationStep;
import org.apache.fineract.los.domain.enums.FineractIntegrationStatus;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.apache.fineract.los.exception.StaleDisbursementLeaseException;
import org.apache.fineract.los.repository.DisbursementOperationAttemptEventRepository;
import org.apache.fineract.los.repository.DisbursementOperationAttemptRepository;
import org.apache.fineract.los.repository.DisbursementOperationRepository;
import org.apache.fineract.los.repository.LoanApplicationRepository;
import org.apache.fineract.los.statemachine.LoanOriginationStateMachine;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Short transaction boundary for operation claims and durable workflow progress. */
@Service
@RequiredArgsConstructor
public class DisbursementOperationPersistence {

  private final DisbursementOperationRepository operationRepository;
  private final DisbursementOperationAttemptRepository attemptRepository;
  private final DisbursementOperationAttemptEventRepository eventRepository;
  private final LoanApplicationRepository applicationRepository;
  private final LoanOriginationStateMachine stateMachine;

  @Transactional
  public DisbursementOperation getOrCreate(final LoanApplication application) {
    final UUID id = UUID.randomUUID();
    operationRepository.insertIfAbsent(
        id,
        application.getTenantId(),
        application.getId(),
        application.getApplicationRef(),
        "LOS-" + id,
        "LOS-DISB-" + id);
    return operationRepository
        .findByLoanApplicationIdAndTenantId(application.getId(), application.getTenantId())
        .orElseThrow(() -> new IllegalStateException("Disbursement operation was not persisted"));
  }

  @Transactional(readOnly = true)
  public DisbursementOperation find(final Long applicationId, final String tenantId) {
    return operationRepository
        .findByLoanApplicationIdAndTenantId(applicationId, tenantId)
        .orElse(null);
  }

  @Transactional
  public boolean claimInitial(
      final UUID id, final String tenantId, final UUID owner, final int leaseSeconds) {
    return operationRepository.claimInitialExecution(id, tenantId, owner, leaseSeconds) == 1;
  }

  @Transactional
  public boolean claimNext(
      final UUID id,
      final String tenantId,
      final DisbursementOperationStep step,
      final UUID owner,
      final int leaseSeconds) {
    return operationRepository.claimNextExecution(id, tenantId, step, owner, leaseSeconds) == 1;
  }

  @Transactional
  public boolean claimForReconciliation(
      final UUID id,
      final String tenantId,
      final DisbursementOperationStep step,
      final UUID owner,
      final int leaseSeconds) {
    return operationRepository.claimForReconciliation(id, tenantId, step, owner, leaseSeconds) == 1;
  }

  @Transactional
  public DisbursementOperation assignLegacyTransactionExternalId(
      final DisbursementOperation operation, final UUID owner) {
    if (operation.getDisbursementTransactionExternalId() != null) {
      return operation;
    }
    final int updated =
        operationRepository.assignLegacyTransactionExternalId(
            operation.getId(),
            operation.getTenantId(),
            owner,
            operation.getFencingToken(),
            operation.getCurrentStep());
    if (updated != 1) {
      throw new StaleDisbursementLeaseException();
    }
    return operationRepository
        .findByIdAndTenantId(operation.getId(), operation.getTenantId())
        .orElseThrow(() -> new IllegalStateException("Disbursement operation disappeared"));
  }

  @Transactional
  public DisbursementOperationAttempt startAttempt(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementLeaseMode mode,
      final String requestHash) {
    final String state =
        mode == DisbursementLeaseMode.EXECUTE_STEP ? "IN_PROGRESS" : "RECOVERY_REQUIRED";
    if (!operationRepository.hasCurrentLease(
        operation.getId(),
        operation.getTenantId(),
        state,
        mode.name(),
        owner,
        operation.getFencingToken(),
        operation.getCurrentStep())) {
      throw new StaleDisbursementLeaseException();
    }
    final List<DisbursementOperationAttempt> attempts =
        attemptRepository.findAllByOperationIdAndTenantIdOrderByAttemptNumberAsc(
            operation.getId(), operation.getTenantId());
    final DisbursementOperationAttempt attempt =
        DisbursementOperationAttempt.start(
            operation.getId(),
            operation.getTenantId(),
            operation.getCurrentStep(),
            attempts.size() + 1,
            operation.getFencingToken(),
            mode);
    attemptRepository.saveAndFlush(attempt);
    eventRepository.saveAndFlush(DisbursementOperationAttemptEvent.start(attempt, requestHash));
    return attempt;
  }

  @Transactional
  public void validationSucceeded(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final String snapshot,
      final String requestHash) {
    requireUpdated(
        operationRepository.advanceValidatedProduct(
            operation.getId(),
            operation.getTenantId(),
            owner,
            operation.getFencingToken(),
            snapshot,
            requestHash));
    outcome(
        attempt,
        DisbursementAttemptState.SUCCEEDED,
        null,
        null,
        requestCorrelationId(),
        null,
        null);
  }

  @Transactional
  public void validationReconciled(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final String snapshot,
      final String requestHash) {
    requireUpdated(
        operationRepository.advanceReconciledValidation(
            operation.getId(),
            operation.getTenantId(),
            owner,
            operation.getFencingToken(),
            snapshot,
            requestHash));
    outcome(
        attempt,
        DisbursementAttemptState.RECONCILED_SUCCESS,
        null,
        null,
        requestCorrelationId(),
        null,
        null);
  }

  @Transactional
  public void executionStepSucceeded(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Long loanId) {
    requireUpdated(
        operationRepository.advanceSuccessfulExecutionStep(
            operation.getId(),
            operation.getTenantId(),
            owner,
            operation.getFencingToken(),
            operation.getCurrentStep(),
            loanId));
    persistApplicationProgress(operation, loanId);
    outcome(
        attempt,
        DisbursementAttemptState.SUCCEEDED,
        null,
        null,
        requestCorrelationId(),
        loanId,
        null);
  }

  @Transactional
  public void reconciliationStepSucceeded(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Long loanId) {
    requireUpdated(
        operationRepository.advanceReconciledSuccess(
            operation.getId(),
            operation.getTenantId(),
            owner,
            operation.getFencingToken(),
            operation.getCurrentStep(),
            loanId));
    persistApplicationProgress(operation, loanId);
    outcome(
        attempt,
        DisbursementAttemptState.RECONCILED_SUCCESS,
        null,
        null,
        requestCorrelationId(),
        loanId,
        null);
  }

  @Transactional
  public void completeVerification(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final boolean reconciliation,
      final Long transactionId,
      final java.time.LocalDate actualDisbursementDate) {
    if (actualDisbursementDate == null) {
      throw new IllegalStateException("Verified disbursement transaction date is required.");
    }
    requireUpdated(
        operationRepository.completeAfterVerification(
            operation.getId(), operation.getTenantId(), owner, operation.getFencingToken()));
    final LoanApplication application =
        applicationRepository
            .findByIdAndTenantId(operation.getLoanApplicationId(), operation.getTenantId())
            .orElseThrow(() -> new IllegalStateException("Disbursement application disappeared"));
    application.setFineractLoanId(operation.getFineractLoanId());
    application.setFineractIntegrationStatus(FineractIntegrationStatus.LOAN_DISBURSED);
    if (application.getStatus() != LoanApplicationStatus.DISBURSED) {
      stateMachine.transition(application, LoanApplicationStatus.DISBURSED);
    }
    application.setActualDisbursementDate(actualDisbursementDate);
    applicationRepository.save(application);
    outcome(
        attempt,
        reconciliation
            ? DisbursementAttemptState.RECONCILED_SUCCESS
            : DisbursementAttemptState.SUCCEEDED,
        null,
        null,
        requestCorrelationId(),
        operation.getFineractLoanId(),
        transactionId);
  }

  @Transactional
  public void uncertainOutcome(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId,
      final Long loanId,
      final Long transactionId) {
    uncertainOutcome(
        operation,
        owner,
        attempt,
        status,
        classification,
        correlationId,
        loanId,
        transactionId,
        null);
  }

  @Transactional
  public void uncertainOutcome(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId,
      final Long loanId,
      final Long transactionId,
      final String upstreamErrorCode) {
    final int updated =
        operation.getOperationState() == DisbursementOperationState.RECOVERY_REQUIRED
            ? operationRepository.releaseReconciliationLeaseForRetry(
                operation.getId(),
                operation.getTenantId(),
                owner,
                operation.getFencingToken(),
                operation.getCurrentStep())
            : operationRepository.releaseForReconciliation(
                operation.getId(),
                operation.getTenantId(),
                owner,
                operation.getFencingToken(),
                operation.getCurrentStep());
    requireUpdated(updated);
    outcome(
        attempt,
        DisbursementAttemptState.OUTCOME_UNKNOWN,
        status,
        classification,
        upstreamErrorCode,
        correlationId,
        loanId,
        transactionId);
  }

  @Transactional
  public void definitiveFailure(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId) {
    definitiveFailure(operation, owner, attempt, status, classification, correlationId, null);
  }

  @Transactional
  public void definitiveFailure(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId,
      final String upstreamErrorCode) {
    requireUpdated(
        operationRepository.failDefinitively(
            operation.getId(),
            operation.getTenantId(),
            owner,
            operation.getFencingToken(),
            operation.getCurrentStep()));
    applicationRepository
        .findByIdAndTenantId(operation.getLoanApplicationId(), operation.getTenantId())
        .ifPresent(
            application -> {
              application.setFineractIntegrationStatus(FineractIntegrationStatus.FAILED);
              applicationRepository.save(application);
            });
    outcome(
        attempt,
        DisbursementAttemptState.DEFINITIVE_FAILURE,
        status,
        classification,
        upstreamErrorCode,
        correlationId,
        null,
        null);
  }

  @Transactional
  public void operatorActionRequired(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId,
      final Long loanId,
      final Long transactionId) {
    operatorActionRequired(
        operation,
        owner,
        attempt,
        status,
        classification,
        correlationId,
        loanId,
        transactionId,
        null);
  }

  @Transactional
  public void operatorActionRequired(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId,
      final Long loanId,
      final Long transactionId,
      final String upstreamErrorCode) {
    if (operation.getOperationState().name().equals("IN_PROGRESS")) {
      requireUpdated(
          operationRepository.moveExecutionToRecoveryForOperator(
              operation.getId(),
              operation.getTenantId(),
              owner,
              operation.getFencingToken(),
              operation.getCurrentStep(),
              loanId));
    }
    requireUpdated(
        operationRepository.requireOperatorAction(
            operation.getId(),
            operation.getTenantId(),
            owner,
            operation.getFencingToken(),
            operation.getCurrentStep()));
    outcome(
        attempt,
        DisbursementAttemptState.OPERATOR_ACTION_REQUIRED,
        status,
        classification,
        upstreamErrorCode,
        correlationId,
        loanId,
        transactionId);
  }

  private void persistApplicationProgress(
      final DisbursementOperation operation, final Long loanId) {
    final LoanApplication application =
        applicationRepository
            .findByIdAndTenantId(operation.getLoanApplicationId(), operation.getTenantId())
            .orElseThrow(() -> new IllegalStateException("Disbursement application disappeared"));
    if (loanId != null) {
      application.setFineractLoanId(loanId);
    }
    if (operation.getCurrentStep().name().equals("CREATE_LOAN")) {
      application.setFineractIntegrationStatus(FineractIntegrationStatus.LOAN_CREATED);
    } else if (operation.getCurrentStep().name().equals("APPROVE_LOAN")) {
      application.setFineractIntegrationStatus(FineractIntegrationStatus.LOAN_APPROVED);
    }
    applicationRepository.save(application);
  }

  private void outcome(
      final DisbursementOperationAttempt attempt,
      final DisbursementAttemptState state,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId,
      final Long loanId) {
    outcome(attempt, state, status, classification, correlationId, loanId, null);
  }

  private static String requestCorrelationId() {
    final String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
    return correlationId != null && correlationId.matches("[A-Za-z0-9._:-]{1,100}")
        ? correlationId
        : null;
  }

  private void outcome(
      final DisbursementOperationAttempt attempt,
      final DisbursementAttemptState state,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId,
      final Long loanId,
      final Long transactionId) {
    outcome(attempt, state, status, classification, null, correlationId, loanId, transactionId);
  }

  private void outcome(
      final DisbursementOperationAttempt attempt,
      final DisbursementAttemptState state,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String upstreamErrorCode,
      final String correlationId,
      final Long loanId,
      final Long transactionId) {
    final DisbursementOperationAttempt persisted =
        attemptRepository
            .findByAttemptIdAndOperationIdAndTenantId(
                attempt.getAttemptId(), attempt.getOperationId(), attempt.getTenantId())
            .orElseThrow(() -> new IllegalStateException("Disbursement attempt disappeared"));
    eventRepository.saveAndFlush(
        DisbursementOperationAttemptEvent.outcome(
            persisted,
            state,
            status,
            classification,
            upstreamErrorCode,
            correlationId,
            loanId,
            transactionId));
  }

  private static void requireUpdated(final int updated) {
    if (updated != 1) {
      throw new StaleDisbursementLeaseException();
    }
  }
}
