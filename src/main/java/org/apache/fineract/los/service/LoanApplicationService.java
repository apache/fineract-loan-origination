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

package org.apache.fineract.los.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.los.domain.ApplicantProfile;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.apache.fineract.los.dto.request.CreateLoanApplicationRequest;
import org.apache.fineract.los.exception.ApplicantProfileNotFoundException;
import org.apache.fineract.los.exception.ApplicationNotFoundException;
import org.apache.fineract.los.repository.ApplicantProfileRepository;
import org.apache.fineract.los.repository.LoanApplicationRepository;
import org.apache.fineract.los.statemachine.LoanOriginationStateMachine;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Service layer responsible for the lifecycle of a {@link LoanApplication}: creation, submission,
 * and movement into review.
 *
 * <p>All status mutation is delegated exclusively to {@link LoanOriginationStateMachine} — this
 * class never calls {@code application.setStatus(...)} directly, matching the design contract
 * documented on {@link LoanApplication}.
 *
 * <p>Credit scoring is triggered from here (via {@link CreditScoringService}) the moment an
 * application first enters {@code UNDER_REVIEW} — the state where the entity's own Javadoc says
 * scoring "runs automatically on entry to this state."
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoanApplicationService {

  private static final String REFERENCE_TEMPLATE = "LOS-%d-%05d";

  private final LoanApplicationRepository loanApplicationRepository;
  private final ApplicantProfileRepository applicantProfileRepository;
  private final LoanOriginationStateMachine stateMachine;
  private final CreditScoringService creditScoringService;
  private final org.apache.fineract.los.repository.ApprovalStageRepository approvalStageRepository;
  private final org.apache.fineract.los.workflow.ApprovalWorkflowProperties workflowProperties;
  private final JdbcTemplate jdbcTemplate;
  private final Clock businessClock;

  /**
   * Creates a new loan application together with its linked applicant profile, in DRAFT status.
   *
   * @param request validated creation payload
   * @param tenantId institution identifier from the request header
   * @return the persisted, DRAFT-status application
   */
  @Transactional
  public LoanApplication createApplication(
      final CreateLoanApplicationRequest request, final String tenantId) {

    if (request == null) {
      throw new IllegalArgumentException("CreateLoanApplicationRequest must not be null");
    }
    if (!StringUtils.hasText(tenantId)) {
      throw new IllegalArgumentException("tenantId must not be blank");
    }

    final LoanApplication application = new LoanApplication();
    application.setTenantId(tenantId);
    application.setStatus(LoanApplicationStatus.DRAFT);
    application.setRequestedAmount(request.getRequestedAmount());
    application.setCurrency(
        StringUtils.hasText(request.getCurrency()) ? request.getCurrency() : "USD");
    application.setLoanPurpose(request.getLoanPurpose());
    application.setTenorMonths(request.getTenorMonths());
    if (request.getExpectedDisbursementDate() == null) {
      throw new IllegalArgumentException("expectedDisbursementDate is required");
    }
    application.setExpectedDisbursementDate(request.getExpectedDisbursementDate());
    application.setFineractLoanProductId(request.getFineractLoanProductId());
    application.setApplicationRef(generateApplicationRef(tenantId));

    final LoanApplication saved = loanApplicationRepository.save(application);

    final ApplicantProfile profile = new ApplicantProfile();
    profile.setApplication(saved);
    profile.setTenantId(tenantId);
    profile.setFullName(request.getApplicant().getFullName());
    profile.setNationalId(request.getApplicant().getNationalId());
    profile.setMonthlyIncome(request.getApplicant().getMonthlyIncome());
    profile.setEmploymentStatus(request.getApplicant().getEmploymentStatus());
    profile.setEmploymentDurationMonths(request.getApplicant().getEmploymentDurationMonths());
    profile.setExistingLoanObligations(
        request.getApplicant().getExistingLoanObligations() == null
            ? BigDecimal.ZERO
            : request.getApplicant().getExistingLoanObligations());
    profile.setFineractClientId(request.getApplicant().getFineractClientId());

    applicantProfileRepository.save(profile);

    log.info(
        "Loan application created: applicationRef={} tenantId={}",
        saved.getApplicationRef(),
        tenantId);

    return saved;
  }

  /**
   * Submits a DRAFT or REFERRED application — transitions it to SUBMITTED via the state machine.
   *
   * <p>When a REFERRED application is resubmitted, it returns to SUBMITTED status and will progress
   * back to UNDER_REVIEW when staff calls moveToUnderReview. The approval stage is preserved — the
   * application resumes at the same workflow stage it was referred from (e.g., if CREDIT_COMMITTEE
   * referred it, CREDIT_COMMITTEE reviews it again after resubmission).
   *
   * @param applicationRef human-readable application reference
   * @param tenantId institution identifier
   * @return the updated application
   */
  @Transactional
  public LoanApplication submit(final String applicationRef, final String tenantId) {
    final LoanApplication application = getApplicationOrThrow(applicationRef, tenantId);
    stateMachine.transition(application, LoanApplicationStatus.SUBMITTED);
    application.setSubmittedAt(LocalDateTime.now(businessClock));
    return loanApplicationRepository.save(application);
  }

  /**
   * Returns all loan applications for the given tenant.
   *
   * <p>Used by the dashboard/list endpoint.
   *
   * @param tenantId institution identifier
   * @return all applications for the tenant
   */
  @Transactional(readOnly = true)
  public List<LoanApplication> getAllApplications(final String tenantId) {
    return getAllApplications(tenantId, 0, 50, null);
  }

  @Transactional(readOnly = true)
  public List<LoanApplication> getAllApplications(
      final String tenantId, final int page, final int size, final LoanApplicationStatus status) {
    if (page < 0 || size < 1 || size > 200) {
      throw new IllegalArgumentException(
          "Pagination must use page >= 0 and size between 1 and 200");
    }
    final var pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
    return (status == null
            ? loanApplicationRepository.findAllByTenantId(tenantId, pageable)
            : loanApplicationRepository.findAllByTenantIdAndStatus(tenantId, status, pageable))
        .getContent();
  }

  /**
   * Moves a SUBMITTED or REFERRED application into UNDER_REVIEW via the state machine, then
   * triggers credit scoring for the application (idempotent — a previously computed score is never
   * recomputed, per {@link CreditScoringService}).
   *
   * @param applicationRef human-readable application reference
   * @param tenantId institution identifier
   * @return the updated application
   */
  @Transactional
  public LoanApplication moveToUnderReview(final String applicationRef, final String tenantId) {
    final LoanApplication application = getApplicationOrThrow(applicationRef, tenantId);

    stateMachine.transition(application, LoanApplicationStatus.UNDER_REVIEW);
    final LoanApplication saved = loanApplicationRepository.save(application);

    creditScoringService.computeAndPersist(saved);

    return saved;
  }

  /**
   * Assembles the full staff detail view for a single application.
   *
   * <p>Combines LoanApplication + ApplicantProfile + CreditScore + ApprovalStages into one {@link
   * StaffApplicationDetailResponse} so the staff dashboard needs only one API call.
   *
   * @param applicationRef human-readable application reference
   * @param tenantId institution identifier
   * @return assembled detail response
   */
  @Transactional(readOnly = true)
  public org.apache.fineract.los.api.dto.response.StaffApplicationDetailResponse getStaffDetail(
      final String applicationRef, final String tenantId) {

    final LoanApplication app = getApplicationOrThrow(applicationRef, tenantId);
    final ApplicantProfile profile = getProfileOrThrow(app);

    // Credit score — may be null if the application hasn't reached UNDER_REVIEW yet
    final org.apache.fineract.los.api.dto.response.StaffApplicationDetailResponse.CreditScoreSummary
        creditScoreSummary =
            creditScoringService
                .findExistingScore(app)
                .map(
                    cs ->
                        org.apache.fineract.los.api.dto.response.StaffApplicationDetailResponse
                            .CreditScoreSummary.builder()
                            .score(cs.getScore())
                            .riskRating(cs.getRiskCategory())
                            .incomeRatioScore(cs.getIncomeRatioScore())
                            .debtBurdenScore(cs.getDebtBurdenScore())
                            .employmentScore(cs.getEmploymentScore())
                            .repaymentHistoryScore(cs.getRepaymentHistoryScore())
                            .loanPurposeScore(cs.getLoanPurposeScore())
                            .scoredAt(cs.getScoredAt())
                            .build())
                .orElse(null);

    // Approval history
    final java.util.List<
            org.apache.fineract.los.api.dto.response.StaffApplicationDetailResponse
                .ApprovalStageSummary>
        stages =
            approvalStageRepository.findAllByApplicationOrderByCreatedAtAsc(app).stream()
                .map(
                    s ->
                        org.apache.fineract.los.api.dto.response.StaffApplicationDetailResponse
                            .ApprovalStageSummary.builder()
                            .stage(s.getStageName())
                            .decision(s.getDecision() != null ? s.getDecision().name() : null)
                            .decidedBy(s.getAssignedOfficer())
                            .decidedAt(s.getDecidedAt())
                            .notes(s.getComments())
                            .build())
                .toList();

    return org.apache.fineract.los.api.dto.response.StaffApplicationDetailResponse.builder()
        .applicationRef(app.getApplicationRef())
        .status(app.getStatus())
        .requestedAmount(app.getRequestedAmount())
        .currency(app.getCurrency())
        .loanPurpose(app.getLoanPurpose())
        .tenorMonths(app.getTenorMonths())
        .submittedAt(app.getSubmittedAt())
        .updatedAt(app.getUpdatedAt())
        .applicantName(profile.getFullName())
        .fineractClientId(profile.getFineractClientId())
        .creditScore(creditScoreSummary)
        .approvalStages(stages)
        .currentApprovalStage(resolveCurrentStageForDetail(app))
        .fineractLoanId(app.getFineractLoanId())
        .fineractIntegrationStatus(
            app.getFineractIntegrationStatus() != null
                ? app.getFineractIntegrationStatus().name()
                : null)
        .approvedOnDate(app.getApprovedOnDate())
        .expectedDisbursementDate(app.getExpectedDisbursementDate())
        .submittedOnDate(app.getSubmittedOnDate())
        .actualDisbursementDate(app.getActualDisbursementDate())
        .build();
  }

  public List<LoanApplication> getApplicationsForFineractClient(
      final Long fineractClientId, final String tenantId) {
    return applicantProfileRepository
        .findAllByFineractClientIdAndTenantId(fineractClientId, tenantId)
        .stream()
        .map(ApplicantProfile::getApplication)
        .toList();
  }

  @Transactional(readOnly = true)
  public List<LoanApplication> getApplicationsForFineractClient(
      final Long fineractClientId, final String tenantId, final Pageable pageable) {
    return applicantProfileRepository
        .findAllByFineractClientIdAndTenantId(fineractClientId, tenantId, pageable)
        .map(ApplicantProfile::getApplication)
        .getContent();
  }

  public Long getFineractClientIdOrThrow(LoanApplication application) {
    return getProfileOrThrow(application).getFineractClientId();
  }

  private String resolveCurrentStageForDetail(final LoanApplication app) {
    if (app.getStatus() != LoanApplicationStatus.UNDER_REVIEW) return null;
    final long approveCount =
        approvalStageRepository.countByApplicationAndDecision(
            app, org.apache.fineract.los.domain.enums.ApprovalDecision.APPROVE);
    final java.util.List<String> stages = workflowProperties.getStages();
    final int index = (int) approveCount;
    return index < stages.size() ? stages.get(index) : null;
  }

  /**
   * Loads an application by reference and tenant, or throws {@link ApplicationNotFoundException}.
   *
   * @param applicationRef human-readable application reference
   * @param tenantId institution identifier
   * @return the matching application
   */
  public LoanApplication getApplicationOrThrow(final String applicationRef, final String tenantId) {
    return loanApplicationRepository
        .findByApplicationRefAndTenantId(applicationRef, tenantId)
        .orElseThrow(() -> new ApplicationNotFoundException(applicationRef, tenantId));
  }

  /**
   * Creates a loan application on behalf of an authenticated customer. Identical to {@link
   * #createApplication} except the applicant's {@code fineractClientId} is always forced to the
   * caller's own client ID — never trusted from the request body — so a customer cannot create an
   * application under someone else's identity.
   *
   * @param request validated creation payload
   * @param tenantId institution identifier
   * @param callerClientId the authenticated customer's own Fineract client ID
   * @return the persisted, DRAFT-status application, owned by the caller
   */
  @Transactional
  public LoanApplication createApplicationForCustomer(
      final CreateLoanApplicationRequest request,
      final String tenantId,
      final Long callerClientId) {

    request.getApplicant().setFineractClientId(callerClientId);
    return createApplication(request, tenantId);
  }

  /**
   * Loads the applicant profile linked to an application, or throws {@link
   * ApplicantProfileNotFoundException}.
   *
   * @param application the parent loan application
   * @return the linked applicant profile
   */
  public ApplicantProfile getProfileOrThrow(final LoanApplication application) {
    return applicantProfileRepository
        .findByApplication(application)
        .orElseThrow(
            () ->
                new ApplicantProfileNotFoundException(
                    application.getApplicationRef(), application.getTenantId()));
  }

  /**
   * Generates a unique, human-readable application reference in the format LOS-{YEAR}-{SEQUENCE},
   * e.g. LOS-2026-00101.
   *
   * <p>Allocates from a PostgreSQL sequence so concurrent requests cannot receive the same
   * application reference.
   *
   * @param tenantId institution identifier
   * @return a reference allocated from the shared database sequence
   */
  private String generateApplicationRef(final String tenantId) {
    final int year = java.time.Year.now().getValue();
    final Long sequence =
        jdbcTemplate.queryForObject("SELECT nextval('loan_application_ref_seq')", Long.class);
    if (sequence == null) {
      throw new IllegalStateException("Application reference sequence returned no value.");
    }
    return String.format(REFERENCE_TEMPLATE, year, sequence);
  }
}
