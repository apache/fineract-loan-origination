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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.fineract.los.bridge.dto.FineractCodeValue;
import org.apache.fineract.los.bridge.dto.FineractCurrencyData;
import org.apache.fineract.los.bridge.dto.FineractLoanApplicationTemplateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanCreateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanDetailsResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanProductResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanTransactionResponse;
import org.apache.fineract.los.domain.ApplicantProfile;
import org.apache.fineract.los.domain.DisbursementOperation;
import org.apache.fineract.los.domain.DisbursementOperationAttempt;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.DisbursementOperationState;
import org.apache.fineract.los.domain.enums.DisbursementOperationStep;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.apache.fineract.los.exception.FineractErrorClassification;
import org.apache.fineract.los.exception.FineractIntegrationException;
import org.apache.fineract.los.exception.FineractRetrySafety;
import org.apache.fineract.los.repository.ApplicantProfileRepository;
import org.apache.fineract.los.repository.LoanApplicationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DisbursementBridgeServiceTest {

  private static final UUID OPERATION_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
  private static final String TENANT = "default";
  private static final String EXTERNAL_REFERENCE = "LOS-aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final String TRANSACTION_EXTERNAL_ID =
      "LOS-DISB-aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final long CLIENT_ID = 23L;
  private static final long PRODUCT_ID = 7L;
  private static final long LOAN_ID = 901L;
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Mock private LoanApplicationRepository applicationRepository;
  @Mock private ApplicantProfileRepository profileRepository;
  @Mock private FineractLoanApiClient fineract;
  @Mock private DisbursementOperationPersistence persistence;

  private LoanApplication application;
  private ApplicantProfile profile;
  private FineractClientProperties properties;
  private DisbursementBridgeService service;
  private ValidatedLoanTermsSnapshot terms;
  private String termsJson;
  private String createRequestHash;

  @BeforeEach
  void setUp() throws Exception {
    application = new LoanApplication();
    application.setId(42L);
    application.setApplicationRef("LOS-2026-00001");
    application.setTenantId(TENANT);
    application.setExpectedDisbursementDate(LocalDate.of(2026, 12, 11));
    application.setStatus(LoanApplicationStatus.SUBMITTED);
    application.setSubmittedAt(LocalDateTime.of(2026, 12, 1, 9, 30));
    application.setStatus(LoanApplicationStatus.APPROVED);
    application.setApprovedOnDate(LocalDate.of(2026, 12, 10));
    application.setCreatedAt(LocalDateTime.of(2026, 12, 1, 9, 30));
    application.setRequestedAmount(new BigDecimal("500.00"));
    application.setCurrency("USD");
    application.setTenorMonths(12);
    application.setFineractLoanProductId(PRODUCT_ID);

    profile = new ApplicantProfile();
    profile.setApplication(application);
    profile.setFineractClientId(CLIENT_ID);

    properties = new FineractClientProperties();
    service =
        new DisbursementBridgeService(
            applicationRepository, profileRepository, fineract, properties, persistence, MAPPER);
    terms =
        LoanProductTermsValidator.validate(
            application, CLIENT_ID, EXTERNAL_REFERENCE, product(), template());
    termsJson = MAPPER.writeValueAsString(terms);
    createRequestHash =
        sha256(
            MAPPER.writeValueAsString(
                LoanProductTermsValidator.toRequest(
                    terms, CLIENT_ID, properties.getLocale(), properties.getDateFormat())));
    when(applicationRepository.findByApplicationRefAndTenantId(
            application.getApplicationRef(), TENANT))
        .thenReturn(Optional.of(application));
    when(profileRepository.findByApplication(application)).thenReturn(Optional.of(profile));
    lenient()
        .when(fineract.getLoanTransactionByExternalId(anyLong(), any()))
        .thenReturn(Optional.of(disbursementTransaction()));
  }

  @Test
  void runsCompleteWorkflowAndReturnsOnlyAfterRemoteTransactionVerification() {
    final DisbursementOperation ready =
        operation(
            DisbursementOperationState.READY,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation validateClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation createReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.CREATE_LOAN,
            null,
            null);
    final DisbursementOperation createClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.CREATE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation approveReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.APPROVE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation approveClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.APPROVE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation disburseReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation disburseClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation verifyReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation verifyClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation completed =
        operation(
            DisbursementOperationState.COMPLETED,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    completedLoan(completed, LOAN_ID);

    when(persistence.find(42L, TENANT))
        .thenReturn(
            null,
            ready,
            validateClaim,
            createReady,
            createClaim,
            approveReady,
            approveClaim,
            disburseReady,
            disburseClaim,
            verifyReady,
            verifyClaim,
            completed);
    when(persistence.claimInitial(eq(OPERATION_ID), eq(TENANT), any(UUID.class), anyInt()))
        .thenReturn(true);
    when(persistence.claimNext(eq(OPERATION_ID), eq(TENANT), any(), any(UUID.class), anyInt()))
        .thenReturn(true, true, true, true);
    when(persistence.startAttempt(any(), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    when(fineract.getLoanProductById(PRODUCT_ID)).thenReturn(product());
    when(fineract.getLoanApplicationTemplate(CLIENT_ID, PRODUCT_ID)).thenReturn(template());
    when(fineract.createLoan(any()))
        .thenReturn(
            FineractLoanCreateResponse.builder().loanId(LOAN_ID).resourceId(LOAN_ID).build());
    when(fineract.approveLoan(eq(LOAN_ID), any()))
        .thenReturn(FineractLoanResponse.builder().loanId(LOAN_ID).build());
    when(fineract.disburseLoan(eq(LOAN_ID), any()))
        .thenReturn(FineractLoanResponse.builder().loanId(LOAN_ID).build());
    when(fineract.getLoan(LOAN_ID))
        .thenReturn(
            remoteLoan("loanStatusType.submitted_and_pending_approval", false, false),
            remoteLoan("loanStatusType.approved", true, false),
            remoteLoan("loanStatusType.active", false, true));
    when(fineract.getLoanTransactions(LOAN_ID))
        .thenReturn(List.of(disbursementTransaction(), nonDisbursementTransaction()));

    assertThat(service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isEqualTo(LOAN_ID);

    verify(fineract)
        .createLoan(
            org.mockito.ArgumentMatchers.argThat(
                request ->
                    request.getExternalId().equals(EXTERNAL_REFERENCE)
                        && request.getInterestRatePerPeriod().compareTo(new BigDecimal("2.5")) == 0
                        && request.getCurrencyCode().equals("USD")));
    verify(fineract)
        .disburseLoan(
            eq(LOAN_ID),
            org.mockito.ArgumentMatchers.argThat(
                request ->
                    TRANSACTION_EXTERNAL_ID.equals(request.getExternalId())
                        && request.getTransactionAmount().compareTo(new BigDecimal("500.00"))
                            == 0));
    verify(fineract).getLoanTransactionByExternalId(LOAN_ID, TRANSACTION_EXTERNAL_ID);
    verify(persistence)
        .completeVerification(
            eq(verifyClaim), any(UUID.class), any(), eq(false), eq(991L), eq(expectedDate()));
  }

  @Test
  void createTimeoutIsRecordedAsUnknownAndNeverContinuesToApprovalOrDisbursement() {
    final DisbursementOperation ready =
        operation(
            DisbursementOperationState.READY,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation validateClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation createReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.CREATE_LOAN,
            null,
            null);
    final DisbursementOperation createClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.CREATE_LOAN,
            termsJson,
            createRequestHash);
    when(createClaim.getFineractLoanId()).thenReturn(null);
    stubThroughCreate(ready, validateClaim, createReady, createClaim);
    when(fineract.getLoanProductById(PRODUCT_ID)).thenReturn(product());
    when(fineract.getLoanApplicationTemplate(CLIENT_ID, PRODUCT_ID)).thenReturn(template());
    final FineractIntegrationException timeout =
        new FineractIntegrationException(
            FineractIntegrationException.Operation.CREATE_LOAN,
            null,
            FineractErrorClassification.TIMEOUT,
            null,
            "corr-42",
            FineractRetrySafety.RECONCILE_BEFORE_RETRY,
            new java.net.SocketTimeoutException("private message"));
    when(fineract.createLoan(any())).thenThrow(timeout);

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isSameAs(timeout);

    verify(persistence)
        .uncertainOutcome(
            eq(createClaim),
            any(UUID.class),
            any(),
            eq(null),
            eq(org.apache.fineract.los.domain.enums.DisbursementErrorClassification.TIMEOUT),
            eq("corr-42"),
            eq(null),
            eq(null));
    verify(fineract, never()).approveLoan(anyLong(), any());
    verify(fineract, never()).disburseLoan(anyLong(), any());
  }

  @Test
  void duplicateLoanExternalId403IsReconciledWithoutRepeatingCreate() {
    final DisbursementOperation ready =
        operation(
            DisbursementOperationState.READY,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation validateClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation createReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.CREATE_LOAN,
            null,
            null);
    final DisbursementOperation createClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.CREATE_LOAN,
            termsJson,
            createRequestHash);
    when(createClaim.getFineractLoanId()).thenReturn(null);
    stubThroughCreate(ready, validateClaim, createReady, createClaim);
    when(fineract.getLoanProductById(PRODUCT_ID)).thenReturn(product());
    when(fineract.getLoanApplicationTemplate(CLIENT_ID, PRODUCT_ID)).thenReturn(template());
    final FineractIntegrationException duplicate =
        new FineractIntegrationException(
            FineractIntegrationException.Operation.CREATE_LOAN,
            403,
            FineractErrorClassification.DUPLICATE_EXTERNAL_ID,
            "error.msg.loan.duplicate.externalId",
            "corr-duplicate-loan",
            FineractRetrySafety.RECONCILE_BEFORE_RETRY,
            null);
    when(fineract.createLoan(any())).thenThrow(duplicate);

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isSameAs(duplicate);

    verify(persistence)
        .uncertainOutcome(
            eq(createClaim),
            any(UUID.class),
            any(),
            eq(403),
            eq(
                org.apache.fineract.los.domain.enums.DisbursementErrorClassification
                    .DUPLICATE_EXTERNAL_ID),
            eq("corr-duplicate-loan"),
            eq(null),
            eq(null),
            eq("error.msg.loan.duplicate.externalId"));
    verify(fineract).createLoan(any());
    verify(fineract, never()).approveLoan(anyLong(), any());
    verify(fineract, never()).disburseLoan(anyLong(), any());
  }

  @Test
  void localPersistenceFailureAfterCreateDoesNotIssueApproval() {
    final DisbursementOperation ready =
        operation(
            DisbursementOperationState.READY,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation validateClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation createReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.CREATE_LOAN,
            null,
            null);
    final DisbursementOperation createClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.CREATE_LOAN,
            termsJson,
            createRequestHash);
    stubThroughCreate(ready, validateClaim, createReady, createClaim);
    when(fineract.getLoanProductById(PRODUCT_ID)).thenReturn(product());
    when(fineract.getLoanApplicationTemplate(CLIENT_ID, PRODUCT_ID)).thenReturn(template());
    when(fineract.createLoan(any()))
        .thenReturn(FineractLoanCreateResponse.builder().loanId(LOAN_ID).build());
    when(fineract.getLoan(LOAN_ID))
        .thenReturn(remoteLoan("loanStatusType.submitted_and_pending_approval", false, false));
    doThrow(new IllegalStateException("local persistence failure"))
        .when(persistence)
        .executionStepSucceeded(eq(createClaim), any(UUID.class), any(), eq(LOAN_ID));

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .hasMessageContaining("local persistence failure");
    verify(fineract, never()).approveLoan(anyLong(), any());
  }

  @Test
  void duplicateStaffRequestCannotStartASecondWorkflow() {
    final DisbursementOperation ready =
        operation(
            DisbursementOperationState.READY,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    when(persistence.find(42L, TENANT)).thenReturn(null, ready);
    when(persistence.claimInitial(eq(OPERATION_ID), eq(TENANT), any(UUID.class), anyInt()))
        .thenReturn(false);

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("already leased");
    verify(fineract, never()).createLoan(any());
    verify(fineract, never()).approveLoan(anyLong(), any());
    verify(fineract, never()).disburseLoan(anyLong(), any());
  }

  @Test
  void productCurrencyMismatchFailsBeforeAnyCreateRequest() {
    final DisbursementOperation ready =
        operation(
            DisbursementOperationState.READY,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    final DisbursementOperation validateClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VALIDATE_PRODUCT,
            null,
            null);
    when(persistence.find(42L, TENANT)).thenReturn(null, ready, validateClaim);
    when(persistence.claimInitial(eq(OPERATION_ID), eq(TENANT), any(UUID.class), anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(any(), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    final FineractLoanProductResponse wrongCurrency = product();
    wrongCurrency.getCurrency().setCode("EUR");
    when(fineract.getLoanProductById(PRODUCT_ID)).thenReturn(wrongCurrency);
    when(fineract.getLoanApplicationTemplate(CLIENT_ID, PRODUCT_ID)).thenReturn(template());

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .hasMessageContaining("currency");

    verify(persistence)
        .definitiveFailure(eq(validateClaim), any(UUID.class), any(), any(), any(), any());
    verify(fineract, never()).createLoan(any());
    verify(fineract, never()).approveLoan(anyLong(), any());
    verify(fineract, never()).disburseLoan(anyLong(), any());
  }

  @Test
  void disbursementTimeoutRecordsUnknownAndDoesNotRetryCommand() {
    final DisbursementOperation disburseReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation disburseClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT)).thenReturn(disburseReady, disburseReady, disburseClaim);
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.DISBURSE_LOAN),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(any(), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    final FineractIntegrationException timeout =
        new FineractIntegrationException(
            FineractIntegrationException.Operation.DISBURSE_LOAN,
            null,
            FineractErrorClassification.TIMEOUT,
            null,
            "corr-disburse",
            FineractRetrySafety.RECONCILE_BEFORE_RETRY,
            new java.net.SocketTimeoutException("sensitive response text"));
    when(fineract.disburseLoan(eq(LOAN_ID), any())).thenThrow(timeout);

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isSameAs(timeout);

    verify(persistence)
        .uncertainOutcome(
            eq(disburseClaim),
            any(UUID.class),
            any(),
            eq(null),
            eq(org.apache.fineract.los.domain.enums.DisbursementErrorClassification.TIMEOUT),
            eq("corr-disburse"),
            eq(LOAN_ID),
            eq(null));
    verify(fineract).disburseLoan(eq(LOAN_ID), any());
    verify(fineract, never()).getLoanTransactions(LOAN_ID);
  }

  @Test
  void duplicateTransactionExternalId400IsReconciledWithoutRepeatingDisbursement() {
    final DisbursementOperation disburseReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation disburseClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT)).thenReturn(disburseReady, disburseReady, disburseClaim);
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.DISBURSE_LOAN),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(any(), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    final FineractIntegrationException duplicate =
        new FineractIntegrationException(
            FineractIntegrationException.Operation.DISBURSE_LOAN,
            400,
            FineractErrorClassification.DUPLICATE_EXTERNAL_ID,
            "validation.msg.loan.transaction.externalId.value.must.be.unique",
            "corr-duplicate-transaction",
            FineractRetrySafety.RECONCILE_BEFORE_RETRY,
            null);
    when(fineract.disburseLoan(eq(LOAN_ID), any())).thenThrow(duplicate);

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isSameAs(duplicate);

    verify(persistence)
        .uncertainOutcome(
            eq(disburseClaim),
            any(UUID.class),
            any(),
            eq(400),
            eq(
                org.apache.fineract.los.domain.enums.DisbursementErrorClassification
                    .DUPLICATE_EXTERNAL_ID),
            eq("corr-duplicate-transaction"),
            eq(LOAN_ID),
            eq(null),
            eq("validation.msg.loan.transaction.externalId.value.must.be.unique"));
    verify(fineract).disburseLoan(eq(LOAN_ID), any());
  }

  @Test
  void expiredUncertainCreateReconcilesByReferenceAndNeverRepeatsCreate() {
    final DisbursementOperation recovering =
        operation(
            DisbursementOperationState.RECOVERY_REQUIRED,
            DisbursementOperationStep.CREATE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation recoveringClaim =
        operation(
            DisbursementOperationState.RECOVERY_REQUIRED,
            DisbursementOperationStep.CREATE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation operatorRequired =
        operation(
            DisbursementOperationState.OPERATOR_ACTION_REQUIRED,
            DisbursementOperationStep.CREATE_LOAN,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT))
        .thenReturn(recovering, recovering, recoveringClaim, operatorRequired);
    when(persistence.claimForReconciliation(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.CREATE_LOAN),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(eq(recoveringClaim), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    when(fineract.getLoanByExternalReference(EXTERNAL_REFERENCE)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("operator review");
    verify(persistence)
        .operatorActionRequired(
            eq(recoveringClaim), any(UUID.class), any(), any(), any(), any(), any(), any());
    verify(fineract, never()).createLoan(any());
    verify(fineract, never()).approveLoan(anyLong(), any());
    verify(fineract, never()).disburseLoan(anyLong(), any());
  }

  @Test
  void recoveredApprovalUsesRemoteStateAndDoesNotRepeatApprovalPost() {
    final DisbursementOperation recovering =
        operation(
            DisbursementOperationState.RECOVERY_REQUIRED,
            DisbursementOperationStep.APPROVE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation claimed =
        operation(
            DisbursementOperationState.RECOVERY_REQUIRED,
            DisbursementOperationStep.APPROVE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation next =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT)).thenReturn(recovering, recovering, claimed, next);
    when(persistence.claimForReconciliation(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.APPROVE_LOAN),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(eq(claimed), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    when(fineract.getLoan(LOAN_ID)).thenReturn(remoteLoan("loanStatusType.approved", true, false));
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.DISBURSE_LOAN),
            any(UUID.class),
            anyInt()))
        .thenReturn(false);

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isInstanceOf(IllegalStateException.class);
    verify(persistence)
        .reconciliationStepSucceeded(eq(claimed), any(UUID.class), any(), eq(LOAN_ID));
    verify(fineract, never()).approveLoan(anyLong(), any());
    verify(fineract, never()).disburseLoan(anyLong(), any());
  }

  @Test
  void expiredUncertainDisbursementUsesTransactionHistoryWithoutRepeatingPost() {
    final DisbursementOperation recovering =
        operation(
            DisbursementOperationState.RECOVERY_REQUIRED,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation claimed =
        operation(
            DisbursementOperationState.RECOVERY_REQUIRED,
            DisbursementOperationStep.DISBURSE_LOAN,
            termsJson,
            createRequestHash);
    final DisbursementOperation next =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT)).thenReturn(recovering, recovering, claimed, next);
    when(persistence.claimForReconciliation(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.DISBURSE_LOAN),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(eq(claimed), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    when(fineract.getLoan(LOAN_ID)).thenReturn(remoteLoan("loanStatusType.active", false, true));
    when(fineract.getLoanTransactions(LOAN_ID)).thenReturn(List.of(disbursementTransaction()));
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.VERIFY_DISBURSEMENT),
            any(UUID.class),
            anyInt()))
        .thenReturn(false);

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isInstanceOf(IllegalStateException.class);
    verify(persistence)
        .reconciliationStepSucceeded(eq(claimed), any(UUID.class), any(), eq(LOAN_ID));
    verify(fineract).getLoanTransactionByExternalId(LOAN_ID, TRANSACTION_EXTERNAL_ID);
    verify(fineract, never()).disburseLoan(anyLong(), any());
  }

  @Test
  void missingDisbursementTransactionRequiresOperatorAndCannotCompleteLos() {
    final DisbursementOperation verifyReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation verifyClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation operatorRequired =
        operation(
            DisbursementOperationState.OPERATOR_ACTION_REQUIRED,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT))
        .thenReturn(verifyReady, verifyReady, verifyClaim, operatorRequired);
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.VERIFY_DISBURSEMENT),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(eq(verifyClaim), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    when(fineract.getLoan(LOAN_ID)).thenReturn(remoteLoan("loanStatusType.active", false, true));
    when(fineract.getLoanTransactionByExternalId(LOAN_ID, TRANSACTION_EXTERNAL_ID))
        .thenReturn(Optional.empty());

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("operator review");
    verify(persistence)
        .operatorActionRequired(
            eq(verifyClaim), any(UUID.class), any(), any(), any(), any(), eq(LOAN_ID), any());
    verify(persistence, never())
        .completeVerification(any(), any(), any(), anyBoolean(), any(), any(LocalDate.class));
  }

  @Test
  void conflictingDisbursementTransactionsRequireOperatorReview() {
    final DisbursementOperation verifyReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation verifyClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation operatorRequired =
        operation(
            DisbursementOperationState.OPERATOR_ACTION_REQUIRED,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT))
        .thenReturn(verifyReady, verifyReady, verifyClaim, operatorRequired);
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.VERIFY_DISBURSEMENT),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(eq(verifyClaim), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    when(fineract.getLoan(LOAN_ID)).thenReturn(remoteLoan("loanStatusType.active", false, true));
    final FineractLoanTransactionResponse additionalDisbursement = disbursementTransaction();
    additionalDisbursement.setId(992L);
    additionalDisbursement.setExternalId("LOS-DISB-OTHER");
    when(fineract.getLoanTransactions(LOAN_ID))
        .thenReturn(List.of(disbursementTransaction(), additionalDisbursement));

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("operator review");
    verify(persistence)
        .operatorActionRequired(
            eq(verifyClaim), any(UUID.class), any(), any(), any(), any(), eq(LOAN_ID), any());
    verify(persistence, never())
        .completeVerification(any(), any(), any(), anyBoolean(), any(), any(LocalDate.class));
  }

  @ParameterizedTest
  @ValueSource(strings = {"MANUALLY_REVERSED", "REVERSAL_EXTERNAL_ID", "REVERSED_ON_DATE"})
  void reversalMetadataPreventsDisbursementCompletion(final String reversalEvidence) {
    final DisbursementOperation verifyReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation verifyClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation operatorRequired =
        operation(
            DisbursementOperationState.OPERATOR_ACTION_REQUIRED,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT))
        .thenReturn(verifyReady, verifyReady, verifyClaim, operatorRequired);
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.VERIFY_DISBURSEMENT),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(eq(verifyClaim), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    when(fineract.getLoan(LOAN_ID)).thenReturn(remoteLoan("loanStatusType.active", false, true));
    final FineractLoanTransactionResponse reversed = disbursementTransaction();
    switch (reversalEvidence) {
      case "MANUALLY_REVERSED" -> reversed.setManuallyReversed(true);
      case "REVERSAL_EXTERNAL_ID" -> reversed.setReversalExternalId("LOS-REVERSAL-1");
      case "REVERSED_ON_DATE" -> reversed.setReversedOnDate(List.of(2026, 12, 4));
      default -> throw new IllegalArgumentException("Unsupported reversal evidence");
    }
    when(fineract.getLoanTransactionByExternalId(LOAN_ID, TRANSACTION_EXTERNAL_ID))
        .thenReturn(Optional.of(reversed));

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("operator review");
    verify(persistence)
        .operatorActionRequired(
            eq(verifyClaim), any(UUID.class), any(), any(), any(), any(), eq(LOAN_ID), eq(991L));
    verify(persistence, never())
        .completeVerification(any(), any(), any(), anyBoolean(), any(), any(LocalDate.class));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "AMOUNT",
        "DATE",
        "TYPE",
        "LOAN_ASSOCIATION",
        "EXTERNAL_ID",
        "ASSOCIATION_EXTERNAL_ID",
        "NET_AMOUNT_PRESENT"
      })
  void mismatchedTransactionEvidenceRequiresOperatorAction(final String mismatch) {
    final DisbursementOperation verifyReady =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation verifyClaim =
        operation(
            DisbursementOperationState.IN_PROGRESS,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    final DisbursementOperation operatorRequired =
        operation(
            DisbursementOperationState.OPERATOR_ACTION_REQUIRED,
            DisbursementOperationStep.VERIFY_DISBURSEMENT,
            termsJson,
            createRequestHash);
    when(persistence.find(42L, TENANT))
        .thenReturn(verifyReady, verifyReady, verifyClaim, operatorRequired);
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.VERIFY_DISBURSEMENT),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(eq(verifyClaim), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
    when(fineract.getLoan(LOAN_ID)).thenReturn(remoteLoan("loanStatusType.active", false, true));
    final FineractLoanTransactionResponse mismatched = disbursementTransaction();
    final FineractLoanTransactionResponse associated = disbursementTransaction();
    switch (mismatch) {
      case "AMOUNT" -> mismatched.setAmount(new BigDecimal("499.00"));
      case "DATE" -> mismatched.setDate(List.of(2026, 12, 4));
      case "TYPE" -> mismatched.getType().setDisbursement(false);
      case "LOAN_ASSOCIATION" -> mismatched.setId(992L);
      case "EXTERNAL_ID" -> mismatched.setExternalId("LOS-DISB-OTHER");
      case "ASSOCIATION_EXTERNAL_ID" -> associated.setExternalId("LOS-DISB-OTHER");
      case "NET_AMOUNT_PRESENT" -> mismatched.setNetDisbursalAmount(new BigDecimal("500.00"));
      default -> throw new IllegalArgumentException("Unsupported mismatch case");
    }
    when(fineract.getLoanTransactionByExternalId(LOAN_ID, TRANSACTION_EXTERNAL_ID))
        .thenReturn(Optional.of(mismatched));
    if ("ASSOCIATION_EXTERNAL_ID".equals(mismatch)) {
      when(fineract.getLoanTransactions(LOAN_ID)).thenReturn(List.of(associated));
    }

    assertThatThrownBy(
            () -> service.executeFullDisbursement(application.getApplicationRef(), TENANT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("operator review");
    verify(persistence)
        .operatorActionRequired(
            eq(verifyClaim), any(UUID.class), any(), any(), any(), any(), eq(LOAN_ID), any());
    verify(persistence, never())
        .completeVerification(any(), any(), any(), anyBoolean(), any(), any(LocalDate.class));
  }

  private void stubThroughCreate(
      final DisbursementOperation ready,
      final DisbursementOperation validateClaim,
      final DisbursementOperation createReady,
      final DisbursementOperation createClaim) {
    when(persistence.find(42L, TENANT))
        .thenReturn(null, ready, validateClaim, createReady, createClaim);
    when(persistence.claimInitial(eq(OPERATION_ID), eq(TENANT), any(UUID.class), anyInt()))
        .thenReturn(true);
    when(persistence.claimNext(
            eq(OPERATION_ID),
            eq(TENANT),
            eq(DisbursementOperationStep.CREATE_LOAN),
            any(UUID.class),
            anyInt()))
        .thenReturn(true);
    when(persistence.startAttempt(any(), any(UUID.class), any(), any()))
        .thenReturn(mock(DisbursementOperationAttempt.class));
  }

  private DisbursementOperation operation(
      final DisbursementOperationState state,
      final DisbursementOperationStep step,
      final String snapshot,
      final String hash) {
    final DisbursementOperation operation = mock(DisbursementOperation.class);
    lenient().when(operation.getId()).thenReturn(OPERATION_ID);
    lenient().when(operation.getTenantId()).thenReturn(TENANT);
    lenient().when(operation.getLoanApplicationId()).thenReturn(42L);
    lenient().when(operation.getApplicationRef()).thenReturn(application.getApplicationRef());
    lenient().when(operation.getExternalReference()).thenReturn(EXTERNAL_REFERENCE);
    lenient()
        .when(operation.getDisbursementTransactionExternalId())
        .thenReturn(TRANSACTION_EXTERNAL_ID);
    lenient().when(operation.getOperationState()).thenReturn(state);
    lenient().when(operation.getCurrentStep()).thenReturn(step);
    lenient().when(operation.getFencingToken()).thenReturn(4L);
    lenient().when(operation.getFineractLoanId()).thenReturn(LOAN_ID);
    lenient().when(operation.getValidatedTermsSnapshot()).thenReturn(snapshot);
    lenient().when(operation.getRequestSha256()).thenReturn(hash);
    return operation;
  }

  private void completedLoan(final DisbursementOperation operation, final Long loanId) {
    when(operation.getFineractLoanId()).thenReturn(loanId);
  }

  private FineractLoanProductResponse product() {
    final FineractLoanProductResponse product = new FineractLoanProductResponse();
    product.setId(PRODUCT_ID);
    product.setCurrency(currency());
    product.setMinPrincipal(new BigDecimal("100"));
    product.setMaxPrincipal(new BigDecimal("10000"));
    product.setMinLoanTermFrequency(1);
    product.setMaxLoanTermFrequency(36);
    product.setLoanTermFrequencyType(code(2));
    product.setRepaymentEvery(1);
    product.setNumberOfRepayments(12);
    product.setRepaymentFrequencyType(code(2));
    product.setInterestRatePerPeriod(new BigDecimal("2.5"));
    product.setInterestRateFrequencyType(code(2));
    product.setAmortizationType(code(1));
    product.setInterestType(code(0));
    product.setInterestCalculationPeriodType(code(1));
    product.setTransactionProcessingStrategyCode("standard");
    product.setIsInterestRecalculationEnabled(false);
    product.setMultiDisburseLoan(false);
    return product;
  }

  private FineractLoanApplicationTemplateResponse template() {
    final FineractLoanApplicationTemplateResponse template =
        new FineractLoanApplicationTemplateResponse();
    template.setClientId(CLIENT_ID);
    template.setProductId(PRODUCT_ID);
    template.setCurrency(currency());
    template.setMinPrincipal(new BigDecimal("100"));
    template.setMaxPrincipal(new BigDecimal("10000"));
    template.setMinLoanTermFrequency(1);
    template.setMaxLoanTermFrequency(36);
    template.setLoanTermFrequencyType(code(2));
    template.setRepaymentEvery(1);
    template.setNumberOfRepayments(12);
    template.setRepaymentFrequencyType(code(2));
    template.setInterestRatePerPeriod(new BigDecimal("2.5"));
    template.setInterestRateFrequencyType(code(2));
    template.setAmortizationType(code(1));
    template.setInterestType(code(0));
    template.setInterestCalculationPeriodType(code(1));
    template.setTransactionProcessingStrategyCode("standard");
    return template;
  }

  private FineractLoanDetailsResponse remoteLoan(
      final String statusCode, final boolean approved, final boolean active) {
    final FineractLoanDetailsResponse loan = new FineractLoanDetailsResponse();
    loan.setId(LOAN_ID);
    loan.setExternalId(EXTERNAL_REFERENCE);
    loan.setClientId(CLIENT_ID);
    loan.setLoanProductId(PRODUCT_ID);
    loan.setPrincipal(terms.principal());
    loan.setCurrency(currency());
    loan.setLoanTermFrequency(terms.loanTermFrequency());
    loan.setLoanTermFrequencyType(code(terms.loanTermFrequencyType()));
    loan.setNumberOfRepayments(terms.numberOfRepayments());
    loan.setRepaymentEvery(terms.repaymentEvery());
    loan.setRepaymentFrequencyType(code(terms.repaymentFrequencyType()));
    loan.setInterestRatePerPeriod(terms.interestRatePerPeriod());
    loan.setInterestRateFrequencyType(code(terms.interestRateFrequencyType()));
    loan.setAmortizationType(code(terms.amortizationType()));
    loan.setInterestType(code(terms.interestType()));
    loan.setInterestCalculationPeriodType(code(terms.interestCalculationPeriodType()));
    loan.setTransactionProcessingStrategyCode(terms.transactionProcessingStrategyCode());
    final FineractCodeValue status = code(statusCode);
    status.setActive(active);
    status.setWaitingForDisbursal(approved);
    loan.setStatus(status);
    return loan;
  }

  private FineractLoanTransactionResponse disbursementTransaction() {
    final FineractLoanTransactionResponse transaction = new FineractLoanTransactionResponse();
    transaction.setId(991L);
    transaction.setAmount(new BigDecimal("500.00"));
    transaction.setExternalId(TRANSACTION_EXTERNAL_ID);
    transaction.setDate(
        List.of(
            LocalDate.parse(
                    terms.expectedDisbursementDate(),
                    DateTimeFormatter.ofPattern("dd MMMM yyyy", java.util.Locale.ENGLISH))
                .getYear(),
            LocalDate.parse(
                    terms.expectedDisbursementDate(),
                    DateTimeFormatter.ofPattern("dd MMMM yyyy", java.util.Locale.ENGLISH))
                .getMonthValue(),
            LocalDate.parse(
                    terms.expectedDisbursementDate(),
                    DateTimeFormatter.ofPattern("dd MMMM yyyy", java.util.Locale.ENGLISH))
                .getDayOfMonth()));
    final FineractCodeValue type = code(1);
    type.setDisbursement(true);
    transaction.setType(type);
    return transaction;
  }

  private LocalDate expectedDate() {
    return LocalDate.of(2026, 12, 11);
  }

  private FineractLoanTransactionResponse nonDisbursementTransaction() {
    final FineractLoanTransactionResponse transaction = new FineractLoanTransactionResponse();
    transaction.setId(993L);
    transaction.setAmount(new BigDecimal("10.00"));
    final FineractCodeValue type = code(2);
    type.setDisbursement(false);
    transaction.setType(type);
    return transaction;
  }

  private static FineractCurrencyData currency() {
    final FineractCurrencyData currency = new FineractCurrencyData();
    currency.setCode("USD");
    currency.setDecimalPlaces(2);
    currency.setInMultiplesOf(1L);
    return currency;
  }

  private static FineractCodeValue code(final long id) {
    final FineractCodeValue code = new FineractCodeValue();
    code.setId(id);
    return code;
  }

  private static FineractCodeValue code(final String code) {
    final FineractCodeValue value = new FineractCodeValue();
    value.setCode(code);
    return value;
  }

  private static String sha256(final String value) throws Exception {
    return java.util.HexFormat.of()
        .formatHex(
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
  }
}
