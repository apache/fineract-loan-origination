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
 * software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.fineract.los.cucumber.realfineract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.cucumber.java.Before;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.los.bridge.DisbursementBridgeService;
import org.apache.fineract.los.bridge.FineractClientProperties;
import org.apache.fineract.los.bridge.FineractLoanApiClient;
import org.apache.fineract.los.bridge.dto.FineractLoanApplicationTemplateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanProductResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanProductTemplateResponse;
import org.apache.fineract.los.domain.DisbursementOperation;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.ApprovalDecision;
import org.apache.fineract.los.domain.enums.DisbursementOperationState;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.apache.fineract.los.dto.request.ApprovalDecisionRequest;
import org.apache.fineract.los.dto.request.CreateLoanApplicationRequest;
import org.apache.fineract.los.exception.FineractErrorClassification;
import org.apache.fineract.los.exception.FineractIntegrationException;
import org.apache.fineract.los.repository.DisbursementOperationRepository;
import org.apache.fineract.los.repository.LoanApplicationRepository;
import org.apache.fineract.los.service.ApprovalWorkflowService;
import org.apache.fineract.los.service.LoanApplicationService;
import org.apache.fineract.los.workflow.ApprovalWorkflowProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

public class RealFineractDisbursementSteps {

  @Autowired private FineractLoanApiClient fineract;

  @Autowired private FineractClientProperties fineractProperties;

  @Autowired private FaultInjectingFineractLoanApiClient faultInjectingClient;

  @Autowired private LoanApplicationService loanApplicationService;

  @Autowired private ApprovalWorkflowService approvalWorkflowService;

  @Autowired private ApprovalWorkflowProperties workflowProperties;

  @Autowired private DisbursementBridgeService disbursementBridgeService;

  @Autowired private LoanApplicationRepository loanApplicationRepository;

  @Autowired private DisbursementOperationRepository disbursementOperationRepository;

  private RealFineractTestSettings settings;
  private String applicationRef;
  private Long loanId;

  @Before("@real-fineract")
  public void validateOptInConfiguration() {
    settings = RealFineractTestSettings.fromEnvironment(System.getenv());
    assertThat(fineractProperties.isMockEnabled()).isFalse();
    assertThat(fineractProperties.getBaseUrl()).isEqualTo(settings.baseUrl());
    assertThat(fineractProperties.getTenantId()).isEqualTo(settings.tenantId());
    assertThat(fineractProperties.getTenantHeaderName()).isEqualTo(settings.tenantHeaderName());
    faultInjectingClient.resetAndArm(settings.lostResponseAfter());
  }

  @Given("the production adapter reads the configured client, product, and loan templates")
  public void readsConfiguredFineractFixtures() {
    final var client = fineract.getClientById(settings.clientId());
    assertThat(client.getId()).isEqualTo(settings.clientId());
    assertThat(client.getActive()).isTrue();

    final FineractLoanProductResponse product =
        fineract.getLoanProductById(settings.loanProductId());
    assertThat(product.getId()).isEqualTo(settings.loanProductId());

    final FineractLoanProductTemplateResponse productTemplate = fineract.getLoanProductTemplate();
    assertThat(productTemplate).isNotNull();
    final FineractLoanApplicationTemplateResponse loanTemplate =
        fineract.getLoanApplicationTemplate(settings.clientId(), settings.loanProductId());
    assertThat(loanTemplate.getClientId()).isEqualTo(settings.clientId());
    assertThat(loanTemplate.getProductId()).isEqualTo(settings.loanProductId());
  }

  @When("the LOS submits and approves an application and disbursement begins")
  public void submitsAndApprovesApplication() {
    final CreateLoanApplicationRequest request =
        CreateLoanApplicationRequest.builder()
            .requestedAmount(settings.principal())
            .currency(settings.currency())
            .loanPurpose("OTHER")
            .tenorMonths(settings.tenorMonths())
            .expectedDisbursementDate(settings.expectedDisbursementDate())
            .fineractLoanProductId(settings.loanProductId())
            .applicant(
                CreateLoanApplicationRequest.ApplicantDetails.builder()
                    .fullName("Disposable Fineract Integration Applicant")
                    .monthlyIncome(new BigDecimal("10000.00"))
                    .employmentStatus("EMPLOYED")
                    .employmentDurationMonths(24)
                    .existingLoanObligations(BigDecimal.ZERO)
                    .fineractClientId(settings.clientId())
                    .build())
            .build();
    final LoanApplication application =
        loanApplicationService.createApplication(request, settings.tenantId());
    applicationRef = application.getApplicationRef();
    loanApplicationService.submit(applicationRef, settings.tenantId());
    loanApplicationService.moveToUnderReview(applicationRef, settings.tenantId());

    for (final String stage : workflowProperties.getStages()) {
      final Authentication reviewer =
          new TestingAuthenticationToken("real-fineract-reviewer-" + stage, null, "ROLE_" + stage);
      approvalWorkflowService.recordDecision(
          applicationRef,
          settings.tenantId(),
          ApprovalDecisionRequest.builder()
              .decision(ApprovalDecision.APPROVE)
              .comments("Approved in isolated integration test")
              .build(),
          reviewer);
    }
    assertThat(applicationStatus()).isEqualTo(LoanApplicationStatus.APPROVED);
  }

  @When("the configured successful Fineract response is lost and the LOS reconciles it")
  public void losesResponseAndReconciles() {
    assertThatThrownBy(
            () ->
                disbursementBridgeService.executeFullDisbursement(
                    applicationRef, settings.tenantId()))
        .isInstanceOf(FineractIntegrationException.class)
        .satisfies(
            failure ->
                assertThat(((FineractIntegrationException) failure).getClassification())
                    .isEqualTo(FineractErrorClassification.TIMEOUT));

    final DisbursementOperation uncertain = operation();
    assertThat(uncertain.getOperationState())
        .isEqualTo(DisbursementOperationState.RECOVERY_REQUIRED);
    assertThat(applicationStatus()).isEqualTo(LoanApplicationStatus.APPROVED);
    assertThat(application().getActualDisbursementDate()).isNull();

    loanId = disbursementBridgeService.executeFullDisbursement(applicationRef, settings.tenantId());
  }

  @Then("the LOS is DISBURSED only after the matching remote loan and transaction are verified")
  public void verifiesRemoteEvidenceAndPersistedDates() {
    final LoanApplication application = application();
    final DisbursementOperation operation = operation();
    final var remoteLoan = fineract.getLoan(loanId);
    assertThat(remoteLoan.getId()).isEqualTo(loanId);
    assertThat(remoteLoan.getExternalId()).isEqualTo(operation.getExternalReference());
    assertThat(remoteLoan.getClientId()).isEqualTo(settings.clientId());
    assertThat(remoteLoan.getLoanProductId()).isEqualTo(settings.loanProductId());
    assertThat(remoteLoan.getPrincipal()).isEqualByComparingTo(settings.principal());
    assertThat(remoteLoan.getCurrency().getCode()).isEqualToIgnoringCase(settings.currency());

    final var matchedTransaction =
        fineract
            .getLoanTransactionByExternalId(
                loanId, operation.getDisbursementTransactionExternalId())
            .orElseThrow();
    assertThat(matchedTransaction.getId()).isPositive();
    assertThat(matchedTransaction.getExternalId())
        .isEqualTo(operation.getDisbursementTransactionExternalId());
    assertThat(matchedTransaction.getType()).isNotNull();
    assertThat(matchedTransaction.getType().getDisbursement()).isTrue();
    assertThat(matchedTransaction.getAmount()).isEqualByComparingTo(settings.principal());
    assertThat(matchedTransaction.getManuallyReversed()).isNotEqualTo(Boolean.TRUE);
    assertThat(matchedTransaction.getReversalExternalId()).isNullOrEmpty();
    assertThat(matchedTransaction.getReversedOnDate()).isNull();
    assertThat(toLocalDate(matchedTransaction.getDate()))
        .isEqualTo(settings.expectedDisbursementDate());

    final List<org.apache.fineract.los.bridge.dto.FineractLoanTransactionResponse> disbursements =
        fineract.getLoanTransactions(loanId).stream()
            .filter(
                transaction ->
                    transaction.getType() != null
                        && Boolean.TRUE.equals(transaction.getType().getDisbursement()))
            .toList();
    assertThat(disbursements).hasSize(1);
    assertThat(disbursements.getFirst().getId()).isEqualTo(matchedTransaction.getId());
    assertThat(disbursements.getFirst().getExternalId())
        .isEqualTo(operation.getDisbursementTransactionExternalId());

    assertThat(application.getExpectedDisbursementDate())
        .isEqualTo(settings.expectedDisbursementDate());
    assertThat(application.getActualDisbursementDate())
        .isEqualTo(settings.expectedDisbursementDate());
    assertThat(application.getStatus()).isEqualTo(LoanApplicationStatus.DISBURSED);
  }

  @Then("loan, approval, and disbursement financial POSTs each occurred once")
  public void financialPostsWereNotRepeated() {
    assertThat(faultInjectingClient.createPostCount()).isEqualTo(1);
    assertThat(faultInjectingClient.approvalPostCount()).isEqualTo(1);
    assertThat(faultInjectingClient.disbursementPostCount()).isEqualTo(1);
  }

  private LoanApplication application() {
    return loanApplicationRepository
        .findByApplicationRefAndTenantId(applicationRef, settings.tenantId())
        .orElseThrow();
  }

  private LoanApplicationStatus applicationStatus() {
    return application().getStatus();
  }

  private DisbursementOperation operation() {
    return disbursementOperationRepository
        .findByLoanApplicationIdAndTenantId(application().getId(), settings.tenantId())
        .orElseThrow();
  }

  private static LocalDate toLocalDate(final List<Integer> date) {
    assertThat(date).hasSize(3);
    return LocalDate.of(date.get(0), date.get(1), date.get(2));
  }
}
