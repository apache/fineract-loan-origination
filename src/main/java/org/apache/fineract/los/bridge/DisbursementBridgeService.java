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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.los.bridge.dto.FineractLoanApplicationTemplateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanCreateRequest;
import org.apache.fineract.los.bridge.dto.FineractLoanCreateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanDetailsResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanProductResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanRequest;
import org.apache.fineract.los.bridge.dto.FineractLoanTransactionResponse;
import org.apache.fineract.los.config.CorrelationIdFilter;
import org.apache.fineract.los.domain.ApplicantProfile;
import org.apache.fineract.los.domain.DisbursementOperation;
import org.apache.fineract.los.domain.DisbursementOperationAttempt;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.DisbursementErrorClassification;
import org.apache.fineract.los.domain.enums.DisbursementLeaseMode;
import org.apache.fineract.los.domain.enums.DisbursementOperationState;
import org.apache.fineract.los.domain.enums.DisbursementOperationStep;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.apache.fineract.los.exception.ApplicantProfileNotFoundException;
import org.apache.fineract.los.exception.ApplicationNotFoundException;
import org.apache.fineract.los.exception.DisbursementNotAllowedException;
import org.apache.fineract.los.exception.FineractErrorClassification;
import org.apache.fineract.los.exception.FineractIntegrationException;
import org.apache.fineract.los.repository.ApplicantProfileRepository;
import org.apache.fineract.los.repository.LoanApplicationRepository;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/** Recoverable, tenant-scoped orchestration for the Fineract create/approve/disburse lifecycle. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DisbursementBridgeService {

  private static final int LEASE_SECONDS = 90;
  private static final DateTimeFormatter DATE_FORMAT =
      DateTimeFormatter.ofPattern("dd MMMM yyyy", Locale.ENGLISH);

  private final LoanApplicationRepository applicationRepository;
  private final ApplicantProfileRepository profileRepository;
  private final FineractLoanApiClient fineract;
  private final FineractClientProperties properties;
  private final DisbursementOperationPersistence persistence;
  private final ObjectMapper objectMapper;

  /** Preserves the staff route contract: a verified operation returns the Fineract loan ID. */
  public Long executeFullDisbursement(final String applicationRef, final String tenantId) {
    final LoanApplication application = loadApplication(applicationRef, tenantId);
    final DisbursementOperation existing = persistence.find(application.getId(), tenantId);
    if (existing != null && existing.getOperationState() == DisbursementOperationState.COMPLETED) {
      return existing.getFineractLoanId();
    }
    if (existing != null
        && (existing.getOperationState() == DisbursementOperationState.FAILED
            || existing.getOperationState()
                == DisbursementOperationState.OPERATOR_ACTION_REQUIRED)) {
      throw new IllegalStateException(
          "Disbursement operation requires operator review before it can continue.");
    }
    validateApproved(application);
    if (application.getExpectedDisbursementDate() == null
        || application.getApprovedOnDate() == null) {
      throw new DisbursementNotAllowedException(
          "Expected disbursement date and recorded final approval date are required.");
    }
    final ApplicantProfile profile =
        profileRepository
            .findByApplication(application)
            .orElseThrow(() -> new ApplicantProfileNotFoundException(applicationRef, tenantId));
    if (profile.getFineractClientId() == null || application.getFineractLoanProductId() == null) {
      throw new DisbursementNotAllowedException(
          "An approved application must have a Fineract client and selected loan product.");
    }

    if (existing == null
        && (application.getFineractLoanId() != null
            || application.getFineractIntegrationStatus() != null)) {
      final DisbursementOperation legacyOperation = persistence.getOrCreate(application);
      final UUID legacyOwner = UUID.randomUUID();
      if (persistence.claimInitial(
          legacyOperation.getId(), legacyOperation.getTenantId(), legacyOwner, LEASE_SECONDS)) {
        final DisbursementOperation claimed = persistence.find(application.getId(), tenantId);
        final DisbursementOperationAttempt attempt =
            persistence.startAttempt(
                claimed, legacyOwner, DisbursementLeaseMode.EXECUTE_STEP, null);
        persistence.operatorActionRequired(
            claimed,
            legacyOwner,
            attempt,
            null,
            DisbursementErrorClassification.UNKNOWN,
            null,
            application.getFineractLoanId(),
            null);
      }
      throw new IllegalStateException(
          "Existing Fineract linkage requires operator reconciliation before automated disbursement.");
    }
    persistence.getOrCreate(application);
    final UUID requestOwner = UUID.randomUUID();
    for (int stepCount = 0; stepCount < 7; stepCount++) {
      final DisbursementOperation operation = persistence.find(application.getId(), tenantId);
      if (operation == null) {
        throw new IllegalStateException("Disbursement operation is unavailable.");
      }
      if (operation.getOperationState() == DisbursementOperationState.COMPLETED) {
        return operation.getFineractLoanId();
      }
      if (operation.getOperationState() == DisbursementOperationState.FAILED
          || operation.getOperationState() == DisbursementOperationState.OPERATOR_ACTION_REQUIRED) {
        throw new IllegalStateException(
            "Disbursement operation requires operator review before it can continue.");
      }

      final DisbursementLeaseMode mode = claim(operation, requestOwner);
      DisbursementOperation claimed = persistence.find(application.getId(), tenantId);
      if (claimed.getDisbursementTransactionExternalId() == null
          && claimed.getCurrentStep().ordinal()
              < DisbursementOperationStep.DISBURSE_LOAN.ordinal()) {
        claimed = persistence.assignLegacyTransactionExternalId(claimed, requestOwner);
      }
      final DisbursementOperationAttempt attempt =
          persistence.startAttempt(
              claimed, requestOwner, mode, attemptIntentHash(claimed, mode, application));
      log.info(
          "Disbursement operation claimed operationId={} tenantId={} state={} step={} mode={} fencingToken={} correlationId={}",
          claimed.getId(),
          claimed.getTenantId(),
          claimed.getOperationState(),
          claimed.getCurrentStep(),
          mode,
          claimed.getFencingToken(),
          MDC.get(CorrelationIdFilter.MDC_KEY));
      if (mode == DisbursementLeaseMode.RECONCILE_ONLY
          && claimed.getDisbursementTransactionExternalId() == null) {
        persistence.operatorActionRequired(
            claimed,
            requestOwner,
            attempt,
            null,
            DisbursementErrorClassification.UNKNOWN,
            null,
            claimed.getFineractLoanId(),
            null);
        throw new IllegalStateException(
            "Legacy disbursement has no transaction identity; operator reconciliation is required.");
      }
      if (mode == DisbursementLeaseMode.RECONCILE_ONLY) {
        reconcile(claimed, requestOwner, attempt, profile, application);
      } else {
        executeStep(claimed, requestOwner, attempt, profile, application);
      }
    }
    final DisbursementOperation finalOperation = persistence.find(application.getId(), tenantId);
    if (finalOperation != null
        && finalOperation.getOperationState() == DisbursementOperationState.COMPLETED) {
      return finalOperation.getFineractLoanId();
    }
    throw new IllegalStateException("Disbursement operation remains in progress.");
  }

  private DisbursementLeaseMode claim(final DisbursementOperation operation, final UUID owner) {
    final boolean claimed;
    if (operation.getOperationState() == DisbursementOperationState.READY) {
      claimed =
          persistence.claimInitial(
              operation.getId(), operation.getTenantId(), owner, LEASE_SECONDS);
      if (claimed) {
        return DisbursementLeaseMode.EXECUTE_STEP;
      }
    } else if (operation.getOperationState() == DisbursementOperationState.IN_PROGRESS
        && operation.getLeaseOwner() == null) {
      claimed =
          persistence.claimNext(
              operation.getId(),
              operation.getTenantId(),
              operation.getCurrentStep(),
              owner,
              LEASE_SECONDS);
      if (claimed) {
        return DisbursementLeaseMode.EXECUTE_STEP;
      }
    }
    if (operation.getOperationState() == DisbursementOperationState.IN_PROGRESS
        || operation.getOperationState() == DisbursementOperationState.RECOVERY_REQUIRED) {
      if (persistence.claimForReconciliation(
          operation.getId(),
          operation.getTenantId(),
          operation.getCurrentStep(),
          owner,
          LEASE_SECONDS)) {
        return DisbursementLeaseMode.RECONCILE_ONLY;
      }
    }
    throw new IllegalStateException(
        "Disbursement operation is already leased or cannot be claimed in its current state.");
  }

  private void executeStep(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final ApplicantProfile profile,
      final LoanApplication application) {
    try {
      switch (operation.getCurrentStep()) {
        case VALIDATE_PRODUCT ->
            validateProduct(operation, owner, attempt, profile, application, false);
        case CREATE_LOAN -> createLoan(operation, owner, attempt, profile);
        case APPROVE_LOAN -> approveLoan(operation, owner, attempt, application);
        case DISBURSE_LOAN -> disburseLoan(operation, owner, attempt);
        case VERIFY_DISBURSEMENT ->
            verifyAndComplete(
                operation, owner, attempt, false, application, profile.getFineractClientId());
      }
    } catch (FineractIntegrationException exception) {
      handleIntegrationFailure(operation, owner, attempt, exception);
      throw exception;
    } catch (IllegalArgumentException exception) {
      if (operation.getCurrentStep() != DisbursementOperationStep.VALIDATE_PRODUCT) {
        throw exception;
      }
      persistence.definitiveFailure(
          operation,
          owner,
          attempt,
          null,
          DisbursementErrorClassification.UPSTREAM_VALIDATION,
          null);
      throw new DisbursementNotAllowedException(
          "Fineract product terms are incompatible with the approved application: "
              + exception.getMessage());
    }
  }

  private void validateProduct(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final ApplicantProfile profile,
      final LoanApplication application,
      final boolean reconciliation) {
    final FineractLoanProductResponse product =
        fineract.getLoanProductById(application.getFineractLoanProductId());
    final FineractLoanApplicationTemplateResponse template =
        fineract.getLoanApplicationTemplate(
            profile.getFineractClientId(), application.getFineractLoanProductId());
    final ValidatedLoanTermsSnapshot snapshot =
        LoanProductTermsValidator.validate(
            application,
            profile.getFineractClientId(),
            operation.getExternalReference(),
            product,
            template);
    final FineractLoanCreateRequest request =
        LoanProductTermsValidator.toRequest(
            snapshot,
            profile.getFineractClientId(),
            properties.getLocale(),
            properties.getDateFormat());
    final String snapshotJson = serialize(snapshot);
    if (reconciliation) {
      persistence.validationReconciled(
          operation, owner, attempt, snapshotJson, sha256(serialize(request)));
    } else {
      persistence.validationSucceeded(
          operation, owner, attempt, snapshotJson, sha256(serialize(request)));
    }
  }

  private void createLoan(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final ApplicantProfile profile) {
    final ValidatedLoanTermsSnapshot snapshot = snapshot(operation);
    final FineractLoanCreateRequest request =
        LoanProductTermsValidator.toRequest(
            snapshot,
            profile.getFineractClientId(),
            properties.getLocale(),
            properties.getDateFormat());
    requireRequestHash(operation, request);
    final FineractLoanCreateResponse created = fineract.createLoan(request);
    if (created == null || created.getLoanId() == null || created.getLoanId() <= 0) {
      throw new IllegalStateException("Fineract create response did not identify a loan.");
    }
    final FineractLoanDetailsResponse remoteLoan = fineract.getLoan(created.getLoanId());
    try {
      verifyCreatedLoan(remoteLoan, snapshot, profile.getFineractClientId());
    } catch (IllegalStateException mismatch) {
      persistence.operatorActionRequired(
          operation,
          owner,
          attempt,
          null,
          DisbursementErrorClassification.UNKNOWN,
          null,
          created.getLoanId(),
          null);
      throw mismatch;
    }
    persistence.executionStepSucceeded(operation, owner, attempt, created.getLoanId());
  }

  private void approveLoan(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final LoanApplication application) {
    final Long loanId = requiredLoanId(operation);
    if (application.getApprovedOnDate() == null) {
      throw new IllegalStateException(
          "A recorded LOS approval date is required before Fineract approval.");
    }
    final String approvedOnDate = application.getApprovedOnDate().format(DATE_FORMAT);
    fineract.approveLoan(
        loanId,
        FineractLoanRequest.builder()
            .approvedOnDate(approvedOnDate)
            .locale(properties.getLocale())
            .dateFormat(properties.getDateFormat())
            .build());
    final FineractLoanDetailsResponse loan = fineract.getLoan(loanId);
    if (!isApproved(loan)) {
      throw new IllegalStateException("Fineract approval was not confirmed by loan state.");
    }
    persistence.executionStepSucceeded(operation, owner, attempt, loanId);
  }

  private void disburseLoan(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt) {
    final Long loanId = requiredLoanId(operation);
    if (operation.getDisbursementTransactionExternalId() == null
        || operation.getDisbursementTransactionExternalId().isBlank()) {
      requireOperator(
          operation, owner, attempt, null, DisbursementErrorClassification.UNKNOWN, loanId, null);
      return;
    }
    final ValidatedLoanTermsSnapshot snapshot = snapshot(operation);
    fineract.disburseLoan(
        loanId,
        FineractLoanRequest.builder()
            .actualDisbursementDate(snapshot.expectedDisbursementDate())
            .transactionAmount(snapshot.principal())
            .externalId(operation.getDisbursementTransactionExternalId())
            .locale(properties.getLocale())
            .dateFormat(properties.getDateFormat())
            .build());
    persistence.executionStepSucceeded(operation, owner, attempt, loanId);
  }

  private void reconcile(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final ApplicantProfile profile,
      final LoanApplication application) {
    try {
      switch (operation.getCurrentStep()) {
        case VALIDATE_PRODUCT ->
            validateProduct(operation, owner, attempt, profile, application, true);
        case CREATE_LOAN -> reconcileCreate(operation, owner, attempt, profile);
        case APPROVE_LOAN -> reconcileApproval(operation, owner, attempt);
        case DISBURSE_LOAN ->
            reconcileDisbursement(operation, owner, attempt, application, profile);
        case VERIFY_DISBURSEMENT ->
            verifyAndComplete(
                operation, owner, attempt, true, application, profile.getFineractClientId());
      }
    } catch (FineractIntegrationException exception) {
      if (exception.getClassification() == FineractErrorClassification.AUTHENTICATION
          || exception.getClassification() == FineractErrorClassification.AUTHORIZATION
          || exception.getClassification() == FineractErrorClassification.NOT_FOUND) {
        requireOperator(
            operation,
            owner,
            attempt,
            exception.getUpstreamStatus(),
            mapClassification(exception.getClassification()),
            operation.getFineractLoanId(),
            null,
            exception.getUpstreamErrorCode());
      } else {
        recordUncertainOutcome(
            operation,
            owner,
            attempt,
            exception.getUpstreamStatus(),
            mapClassification(exception.getClassification()),
            exception.getCorrelationId(),
            operation.getFineractLoanId(),
            null,
            exception.getUpstreamErrorCode());
      }
      throw exception;
    }
  }

  private void reconcileCreate(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final ApplicantProfile profile) {
    final var matching = fineract.getLoanByExternalReference(operation.getExternalReference());
    if (matching.isEmpty()) {
      requireOperator(operation, owner, attempt, null, null, null, null);
      return;
    }
    final ValidatedLoanTermsSnapshot snapshot = snapshot(operation);
    final FineractLoanDetailsResponse loan = matching.get();
    try {
      verifyCreatedLoan(loan, snapshot, profile.getFineractClientId());
    } catch (IllegalStateException mismatch) {
      requireOperator(
          operation,
          owner,
          attempt,
          null,
          DisbursementErrorClassification.UNKNOWN,
          loan.getId(),
          null);
      return;
    }
    persistence.reconciliationStepSucceeded(operation, owner, attempt, loan.getId());
  }

  private void reconcileApproval(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt) {
    final FineractLoanDetailsResponse loan = fineract.getLoan(requiredLoanId(operation));
    if (isApproved(loan)) {
      persistence.reconciliationStepSucceeded(operation, owner, attempt, loan.getId());
      return;
    }
    requireOperator(operation, owner, attempt, null, null, loan.getId(), null);
  }

  private void reconcileDisbursement(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final LoanApplication application,
      final ApplicantProfile profile) {
    final Verification verification =
        verifyRemoteDisbursement(operation, application, profile.getFineractClientId());
    if (verification.valid()) {
      persistence.reconciliationStepSucceeded(
          operation, owner, attempt, operation.getFineractLoanId());
      return;
    }
    requireOperator(
        operation,
        owner,
        attempt,
        null,
        null,
        operation.getFineractLoanId(),
        verification.transactionId());
  }

  private void verifyAndComplete(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final boolean reconciliation,
      final LoanApplication application,
      final Long clientId) {
    final Verification verification = verifyRemoteDisbursement(operation, application, clientId);
    if (!verification.valid()) {
      requireOperator(
          operation,
          owner,
          attempt,
          null,
          DisbursementErrorClassification.UNKNOWN,
          operation.getFineractLoanId(),
          verification.transactionId());
      return;
    }
    persistence.completeVerification(
        operation,
        owner,
        attempt,
        reconciliation,
        verification.transactionId(),
        verification.transactionDate());
  }

  private Verification verifyRemoteDisbursement(
      final DisbursementOperation operation,
      final LoanApplication application,
      final Long clientId) {
    final FineractLoanDetailsResponse loan = fineract.getLoan(requiredLoanId(operation));
    try {
      verifyCreatedLoan(loan, snapshot(operation), clientId);
    } catch (IllegalStateException mismatchedRemoteLoan) {
      return new Verification(false, null);
    }
    if (!isActive(loan)) {
      return new Verification(false, null);
    }
    final String transactionExternalId = operation.getDisbursementTransactionExternalId();
    if (transactionExternalId == null || transactionExternalId.isBlank()) {
      return new Verification(false, null);
    }
    final Optional<FineractLoanTransactionResponse> correlated =
        fineract.getLoanTransactionByExternalId(requiredLoanId(operation), transactionExternalId);
    if (correlated.isEmpty()) {
      return new Verification(false, null);
    }
    final FineractLoanTransactionResponse transaction = correlated.get();
    final boolean amountMatches =
        transaction.getAmount() != null
            && transaction.getAmount().compareTo(application.getRequestedAmount()) == 0;
    final LocalDate expectedDate =
        LocalDate.parse(snapshot(operation).expectedDisbursementDate(), DATE_FORMAT);
    final boolean dateMatches = transactionDateMatches(transaction.getDate(), expectedDate);
    final boolean typeMatches =
        transaction.getType() != null
            && Boolean.TRUE.equals(transaction.getType().getDisbursement());
    final boolean externalIdMatches = transactionExternalId.equals(transaction.getExternalId());
    final boolean unreversed =
        !Boolean.TRUE.equals(transaction.getManuallyReversed())
            && (transaction.getReversalExternalId() == null
                || transaction.getReversalExternalId().isBlank())
            && transaction.getReversedOnDate() == null;
    final boolean netAmountIsUnambiguous = transaction.getNetDisbursalAmount() == null;
    if (!amountMatches
        || !dateMatches
        || !typeMatches
        || !externalIdMatches
        || !unreversed
        || !netAmountIsUnambiguous) {
      return new Verification(false, transaction.getId());
    }
    final List<FineractLoanTransactionResponse> transactions =
        fineract.getLoanTransactions(requiredLoanId(operation));
    final List<FineractLoanTransactionResponse> disbursements =
        transactions.stream()
            .filter(
                associationTransaction ->
                    associationTransaction.getType() != null
                        && Boolean.TRUE.equals(associationTransaction.getType().getDisbursement()))
            .toList();
    if (disbursements.size() != 1) {
      return new Verification(false, transaction.getId());
    }
    final FineractLoanTransactionResponse associatedDisbursement = disbursements.getFirst();
    if (transaction.getId() == null
        || !transaction.getId().equals(associatedDisbursement.getId())
        || !transactionExternalId.equals(associatedDisbursement.getExternalId())) {
      return new Verification(false, transaction.getId());
    }
    return new Verification(true, transaction.getId(), transactionDate(transaction.getDate()));
  }

  private LocalDate transactionDate(final List<Integer> date) {
    if (date == null || date.size() != 3 || date.stream().anyMatch(java.util.Objects::isNull)) {
      return null;
    }
    try {
      return LocalDate.of(date.get(0), date.get(1), date.get(2));
    } catch (java.time.DateTimeException invalidDate) {
      return null;
    }
  }

  private boolean transactionDateMatches(final List<Integer> date, final LocalDate expectedDate) {
    return date != null
        && date.size() == 3
        && date.get(0) != null
        && date.get(1) != null
        && date.get(2) != null
        && date.get(0) == expectedDate.getYear()
        && date.get(1) == expectedDate.getMonthValue()
        && date.get(2) == expectedDate.getDayOfMonth();
  }

  private void verifyCreatedLoan(
      final FineractLoanDetailsResponse loan,
      final ValidatedLoanTermsSnapshot snapshot,
      final Long clientId) {
    if (loan == null
        || loan.getId() == null
        || !snapshot.externalReference().equals(loan.getExternalId())
        || !clientId.equals(loan.getClientId())
        || !snapshot.productId().equals(loan.getLoanProductId())
        || !same(loan.getPrincipal(), snapshot.principal())
        || loan.getCurrency() == null
        || !snapshot.currency().equalsIgnoreCase(loan.getCurrency().getCode())
        || !snapshot.digitsAfterDecimal().equals(loan.getCurrency().getDecimalPlaces())
        || !snapshot
            .inMultiplesOf()
            .equals(
                loan.getCurrency().getInMultiplesOf() == null
                    ? null
                    : loan.getCurrency().getInMultiplesOf().intValue())
        || !same(loan.getLoanTermFrequency(), snapshot.loanTermFrequency())
        || !same(loan.getLoanTermFrequencyType(), snapshot.loanTermFrequencyType())
        || !same(loan.getNumberOfRepayments(), snapshot.numberOfRepayments())
        || !same(loan.getRepaymentEvery(), snapshot.repaymentEvery())
        || !same(loan.getRepaymentFrequencyType(), snapshot.repaymentFrequencyType())
        || !same(loan.getInterestRatePerPeriod(), snapshot.interestRatePerPeriod())
        || !same(loan.getInterestRateFrequencyType(), snapshot.interestRateFrequencyType())
        || !same(loan.getAmortizationType(), snapshot.amortizationType())
        || !same(loan.getInterestType(), snapshot.interestType())
        || !same(loan.getInterestCalculationPeriodType(), snapshot.interestCalculationPeriodType())
        || !snapshot
            .transactionProcessingStrategyCode()
            .equals(loan.getTransactionProcessingStrategyCode())) {
      throw new IllegalStateException(
          "Recovered Fineract loan does not match the validated approved terms.");
    }
  }

  private void handleIntegrationFailure(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final FineractIntegrationException exception) {
    final FineractErrorClassification classification = exception.getClassification();
    final Integer status = exception.getUpstreamStatus();
    if (isFinancialStep(operation.getCurrentStep())
        || (operation.getCurrentStep() == DisbursementOperationStep.CREATE_LOAN
            && exception.getOperation() == FineractIntegrationException.Operation.GET_LOAN)) {
      recordUncertainOutcome(
          operation,
          owner,
          attempt,
          status,
          mapClassification(classification),
          exception.getCorrelationId(),
          operation.getFineractLoanId(),
          null,
          exception.getUpstreamErrorCode());
    } else if (classification == FineractErrorClassification.AUTHENTICATION
        || classification == FineractErrorClassification.AUTHORIZATION
        || classification == FineractErrorClassification.NOT_FOUND) {
      requireOperator(
          operation,
          owner,
          attempt,
          status,
          mapClassification(classification),
          operation.getFineractLoanId(),
          null,
          exception.getUpstreamErrorCode());
    } else {
      recordUncertainOutcome(
          operation,
          owner,
          attempt,
          status,
          mapClassification(classification),
          exception.getCorrelationId(),
          operation.getFineractLoanId(),
          null,
          exception.getUpstreamErrorCode());
    }
  }

  private void requireOperator(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final Long loanId,
      final Long transactionId) {
    requireOperator(operation, owner, attempt, status, classification, loanId, transactionId, null);
  }

  private void recordUncertainOutcome(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final String correlationId,
      final Long loanId,
      final Long transactionId,
      final String upstreamErrorCode) {
    if (upstreamErrorCode == null) {
      persistence.uncertainOutcome(
          operation, owner, attempt, status, classification, correlationId, loanId, transactionId);
    } else {
      persistence.uncertainOutcome(
          operation,
          owner,
          attempt,
          status,
          classification,
          correlationId,
          loanId,
          transactionId,
          upstreamErrorCode);
    }
  }

  private void requireOperator(
      final DisbursementOperation operation,
      final UUID owner,
      final DisbursementOperationAttempt attempt,
      final Integer status,
      final DisbursementErrorClassification classification,
      final Long loanId,
      final Long transactionId,
      final String upstreamErrorCode) {
    log.warn(
        "Disbursement operation requires operator action operationId={} tenantId={} step={} classification={} upstreamStatus={} correlationId={}",
        operation.getId(),
        operation.getTenantId(),
        operation.getCurrentStep(),
        classification,
        status,
        MDC.get(CorrelationIdFilter.MDC_KEY));
    if (upstreamErrorCode == null) {
      persistence.operatorActionRequired(
          operation, owner, attempt, status, classification, null, loanId, transactionId);
    } else {
      persistence.operatorActionRequired(
          operation,
          owner,
          attempt,
          status,
          classification,
          null,
          loanId,
          transactionId,
          upstreamErrorCode);
    }
  }

  private static boolean isFinancialStep(final DisbursementOperationStep step) {
    return step == DisbursementOperationStep.CREATE_LOAN
        || step == DisbursementOperationStep.APPROVE_LOAN
        || step == DisbursementOperationStep.DISBURSE_LOAN;
  }

  private ValidatedLoanTermsSnapshot snapshot(final DisbursementOperation operation) {
    if (operation.getValidatedTermsSnapshot() == null || operation.getRequestSha256() == null) {
      throw new IllegalStateException(
          "Validated loan terms are missing; no financial request will be sent.");
    }
    try {
      return objectMapper.readValue(
          operation.getValidatedTermsSnapshot(), ValidatedLoanTermsSnapshot.class);
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException(
          "Validated loan terms cannot be reconstructed safely.", exception);
    }
  }

  private void requireRequestHash(
      final DisbursementOperation operation, final FineractLoanCreateRequest request) {
    if (!sha256(serialize(request)).equals(operation.getRequestSha256())) {
      throw new IllegalStateException("Loan request no longer matches the validated request hash.");
    }
  }

  private String serialize(final Object value) {
    try {
      return objectMapper.writeValueAsString(value);
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("Unable to persist validated loan terms safely.", exception);
    }
  }

  private String attemptIntentHash(
      final DisbursementOperation operation,
      final DisbursementLeaseMode mode,
      final LoanApplication application) {
    if (mode == DisbursementLeaseMode.RECONCILE_ONLY) {
      return null;
    }
    return switch (operation.getCurrentStep()) {
      case CREATE_LOAN -> operation.getRequestSha256();
      case APPROVE_LOAN -> {
        final ValidatedLoanTermsSnapshot snapshot = snapshot(operation);
        yield sha256(
            serialize(
                FineractLoanRequest.builder()
                    .approvedOnDate(
                        application.getApprovedOnDate() == null
                            ? null
                            : application.getApprovedOnDate().format(DATE_FORMAT))
                    .locale(properties.getLocale())
                    .dateFormat(properties.getDateFormat())
                    .build()));
      }
      case DISBURSE_LOAN -> {
        final ValidatedLoanTermsSnapshot snapshot = snapshot(operation);
        yield sha256(
            serialize(
                FineractLoanRequest.builder()
                    .actualDisbursementDate(snapshot.expectedDisbursementDate())
                    .transactionAmount(snapshot.principal())
                    .externalId(operation.getDisbursementTransactionExternalId())
                    .locale(properties.getLocale())
                    .dateFormat(properties.getDateFormat())
                    .build()));
      }
      case VALIDATE_PRODUCT, VERIFY_DISBURSEMENT -> null;
    };
  }

  private static String sha256(final String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static boolean same(final java.math.BigDecimal left, final java.math.BigDecimal right) {
    return left != null && right != null && left.compareTo(right) == 0;
  }

  private static boolean same(final Integer left, final Integer right) {
    return left != null && right != null && left.equals(right);
  }

  private static boolean same(
      final org.apache.fineract.los.bridge.dto.FineractCodeValue left, final Integer right) {
    return left != null && left.getId() != null && left.getId().intValue() == right;
  }

  private static boolean isApproved(final FineractLoanDetailsResponse loan) {
    return loan != null
        && loan.getStatus() != null
        && ("loanStatusType.approved".equals(loan.getStatus().getCode())
            || Boolean.TRUE.equals(loan.getStatus().getWaitingForDisbursal()));
  }

  private static boolean isActive(final FineractLoanDetailsResponse loan) {
    return loan != null
        && loan.getStatus() != null
        && ("loanStatusType.active".equals(loan.getStatus().getCode())
            || Boolean.TRUE.equals(loan.getStatus().getActive()));
  }

  private static Long requiredLoanId(final DisbursementOperation operation) {
    if (operation.getFineractLoanId() == null) {
      throw new IllegalStateException("Fineract loan ID is not known; reconciliation is required.");
    }
    return operation.getFineractLoanId();
  }

  private static DisbursementErrorClassification mapClassification(
      final FineractErrorClassification classification) {
    return switch (classification) {
      case VALIDATION -> DisbursementErrorClassification.UPSTREAM_VALIDATION;
      case DOMAIN_RULE -> DisbursementErrorClassification.DOMAIN_RULE;
      case INVALID_STATE -> DisbursementErrorClassification.INVALID_STATE;
      case DUPLICATE_EXTERNAL_ID -> DisbursementErrorClassification.DUPLICATE_EXTERNAL_ID;
      case AUTHENTICATION -> DisbursementErrorClassification.AUTHENTICATION;
      case AUTHORIZATION -> DisbursementErrorClassification.AUTHORIZATION;
      case NOT_FOUND -> DisbursementErrorClassification.NOT_FOUND;
      case CONFLICT -> DisbursementErrorClassification.CONFLICT;
      case RATE_LIMITED -> DisbursementErrorClassification.RATE_LIMITED;
      case SERVER_ERROR -> DisbursementErrorClassification.UPSTREAM_SERVER_ERROR;
      case CONNECTION_FAILURE -> DisbursementErrorClassification.CONNECTION_FAILURE;
      case TIMEOUT -> DisbursementErrorClassification.TIMEOUT;
      case TLS_FAILURE -> DisbursementErrorClassification.TLS_FAILURE;
      case INVALID_RESPONSE, UNEXPECTED_RESPONSE ->
          DisbursementErrorClassification.INVALID_RESPONSE;
    };
  }

  private LoanApplication loadApplication(final String applicationRef, final String tenantId) {
    return applicationRepository
        .findByApplicationRefAndTenantId(applicationRef, tenantId)
        .orElseThrow(() -> new ApplicationNotFoundException(applicationRef, tenantId));
  }

  private static void validateApproved(final LoanApplication application) {
    if (application.getStatus() != LoanApplicationStatus.APPROVED) {
      throw new DisbursementNotAllowedException(
          "Disbursement requires an approved loan application.");
    }
  }

  private record Verification(boolean valid, Long transactionId, LocalDate transactionDate) {
    private Verification(final boolean valid, final Long transactionId) {
      this(valid, transactionId, null);
    }
  }
}
