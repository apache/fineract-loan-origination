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

package org.apache.fineract.los.cucumber.steps;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.apache.fineract.los.bridge.DisbursementBridgeService;
import org.apache.fineract.los.bridge.MockFineractLoanApiClient;
import org.apache.fineract.los.domain.ApplicantProfile;
import org.apache.fineract.los.domain.DisbursementOperation;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.ApprovalDecision;
import org.apache.fineract.los.domain.enums.DisbursementOperationState;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.apache.fineract.los.dto.request.ApprovalDecisionRequest;
import org.apache.fineract.los.repository.ApplicantProfileRepository;
import org.apache.fineract.los.repository.DisbursementOperationRepository;
import org.apache.fineract.los.repository.LoanApplicationRepository;
import org.apache.fineract.los.service.ApprovalWorkflowService;
import org.apache.fineract.los.service.LoanApplicationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.TestingAuthenticationToken;

public class DisbursementRecoverySteps {

  private static final String TENANT = "tenant-a";
  private static final LocalDate EXPECTED_DATE = LocalDate.of(2026, 12, 20);

  @Autowired private LoanApplicationRepository applicationRepository;

  @Autowired private ApplicantProfileRepository profileRepository;

  @Autowired private ApprovalWorkflowService approvalWorkflowService;

  @Autowired private LoanApplicationService loanApplicationService;

  @Autowired private DisbursementBridgeService bridgeService;

  @Autowired private DisbursementOperationRepository operationRepository;

  @Autowired private MockFineractLoanApiClient mockFineract;

  private String applicationRef;
  private Throwable bridgeFailure;

  @Given(
      "an approved loan application for tenant {string} with expected disbursement date {string}")
  public void anApprovedLoanApplication(String tenant, String expectedDate) {
    mockFineract.resetScenario();
    applicationRef = "LOS-CUCUMBER-" + UUID.randomUUID();
    LoanApplication application = new LoanApplication();
    application.setApplicationRef(applicationRef);
    application.setTenantId(tenant);
    application.setStatus(LoanApplicationStatus.DRAFT);
    application.setRequestedAmount(new BigDecimal("500.00"));
    application.setCurrency("USD");
    application.setLoanPurpose("Cucumber recovery scenario");
    application.setTenorMonths(12);
    application.setFineractLoanProductId(1L);
    application.setExpectedDisbursementDate(LocalDate.parse(expectedDate));
    LoanApplication saved = applicationRepository.saveAndFlush(application);

    ApplicantProfile profile = new ApplicantProfile();
    profile.setApplication(saved);
    profile.setTenantId(tenant);
    profile.setFullName("Cucumber Applicant");
    profile.setMonthlyIncome(new BigDecimal("2000.00"));
    profile.setEmploymentStatus("EMPLOYED");
    profile.setEmploymentDurationMonths(24);
    profile.setExistingLoanObligations(BigDecimal.ZERO);
    profile.setFineractClientId(777L);
    profileRepository.saveAndFlush(profile);

    loanApplicationService.submit(applicationRef, tenant);
    loanApplicationService.moveToUnderReview(applicationRef, tenant);

    approve(saved.getApplicationRef(), "LOAN_OFFICER", "officer-one");
    approve(saved.getApplicationRef(), "CREDIT_COMMITTEE", "officer-two");
    approve(saved.getApplicationRef(), "BRANCH_MANAGER", "officer-three");
    assertThat(
            applicationRepository
                .findByApplicationRefAndTenantId(applicationRef, tenant)
                .orElseThrow()
                .getStatus())
        .isEqualTo(LoanApplicationStatus.APPROVED);
  }

  @And("the mock Fineract response times out after {word}")
  public void mockResponseTimesOutAfter(String step) {
    mockFineract.failAfter(
        switch (step) {
          case "loan" -> MockFineractLoanApiClient.FailurePoint.AFTER_CREATE;
          case "approval" -> MockFineractLoanApiClient.FailurePoint.AFTER_APPROVAL;
          case "disbursement" -> MockFineractLoanApiClient.FailurePoint.AFTER_DISBURSEMENT;
          default -> throw new IllegalArgumentException("Unknown financial step: " + step);
        });
  }

  @And("the mock Fineract transaction evidence is {word}")
  public void mockTransactionEvidenceIs(String evidence) {
    mockFineract.setEvidenceMode(
        switch (evidence) {
          case "missing" -> MockFineractLoanApiClient.EvidenceMode.MISSING;
          case "duplicate" -> MockFineractLoanApiClient.EvidenceMode.DUPLICATE;
          case "amount-mismatched" -> MockFineractLoanApiClient.EvidenceMode.MISMATCHED_AMOUNT;
          case "loan-mismatched" -> MockFineractLoanApiClient.EvidenceMode.MISMATCHED_LOAN;
          case "reversed" -> MockFineractLoanApiClient.EvidenceMode.REVERSED;
          default -> throw new IllegalArgumentException("Unknown evidence mode: " + evidence);
        });
  }

  @When("the disbursement bridge runs for the application")
  public void bridgeRuns() {
    bridgeFailure = runBridge();
  }

  @When("the disbursement bridge is retried after the uncertain outcome")
  public void bridgeRetriesAfterUncertainOutcome() {
    bridgeFailure = runBridge();
    assertThat(bridgeFailure).isNotNull();
    bridgeFailure = runBridge();
  }

  @Then("the application is DISBURSED with actual disbursement date {string}")
  public void applicationIsDisbursed(String expectedDate) {
    LoanApplication application = application();
    assertThat(bridgeFailure).isNull();
    assertThat(application.getStatus()).isEqualTo(LoanApplicationStatus.DISBURSED);
    assertThat(application.getExpectedDisbursementDate()).isEqualTo(EXPECTED_DATE);
    assertThat(application.getActualDisbursementDate()).isEqualTo(LocalDate.parse(expectedDate));
  }

  @Then("the application remains APPROVED without an actual disbursement date")
  public void applicationRemainsApproved() {
    LoanApplication application = application();
    assertThat(bridgeFailure).isNotNull();
    assertThat(application.getStatus()).isEqualTo(LoanApplicationStatus.APPROVED);
    assertThat(application.getActualDisbursementDate()).isNull();
  }

  @And("each Fineract financial POST was made exactly once")
  public void financialPostsWereMadeOnce() {
    assertThat(mockFineract.getCreatePostCount()).isEqualTo(1);
    assertThat(mockFineract.getApprovePostCount()).isEqualTo(1);
    assertThat(mockFineract.getDisbursePostCount()).isEqualTo(1);
  }

  @And("the disbursement operation requires operator action")
  public void operationRequiresOperatorAction() {
    DisbursementOperation operation =
        operationRepository
            .findByLoanApplicationIdAndTenantId(application().getId(), TENANT)
            .orElseThrow();
    assertThat(operation.getOperationState())
        .isEqualTo(DisbursementOperationState.OPERATOR_ACTION_REQUIRED);
  }

  private void approve(String ref, String role, String username) {
    approvalWorkflowService.recordDecision(
        ref,
        TENANT,
        ApprovalDecisionRequest.builder()
            .decision(ApprovalDecision.APPROVE)
            .comments("Approved for integration test")
            .build(),
        new TestingAuthenticationToken(username, null, "ROLE_" + role));
  }

  private Throwable runBridge() {
    try {
      bridgeService.executeFullDisbursement(applicationRef, TENANT);
      return null;
    } catch (RuntimeException failure) {
      return failure;
    }
  }

  private LoanApplication application() {
    return applicationRepository
        .findByApplicationRefAndTenantId(applicationRef, TENANT)
        .orElseThrow();
  }
}
