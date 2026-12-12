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

package org.apache.fineract.los.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.los.api.dto.response.CreditScoreResponse;
import org.apache.fineract.los.api.dto.response.LoanApplicationResponse;
import org.apache.fineract.los.api.dto.response.StaffApplicationDetailResponse;
import org.apache.fineract.los.bridge.FineractClientProperties;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.apache.fineract.los.dto.request.CreateLoanApplicationRequest;
import org.apache.fineract.los.security.StaffPrincipal;
import org.apache.fineract.los.service.CreditScoringService;
import org.apache.fineract.los.service.LoanApplicationService;
import org.apache.fineract.los.validation.ValidApplicationRef;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API for the loan application lifecycle: create, submit, move to review, and read.
 *
 * <p>Tenant scoping comes from the authenticated staff identity. A Basic-authenticated Fineract
 * operator is bound to the configured Fineract tenant.
 */
@Tag(name = "Loan Applications", description = "Create, submit, and review loan applications")
@RestController
@RequestMapping("/api/v1/loan-applications")
@RequiredArgsConstructor
@PreAuthorize("hasRole('STAFF')")
public class LoanApplicationController {

  private final LoanApplicationService loanApplicationService;
  private final CreditScoringService creditScoringService;
  private final org.apache.fineract.los.service.ApprovalWorkflowService approvalWorkflowService;
  private final FineractClientProperties fineractProperties;

  @Operation(summary = "Create a new loan application in DRAFT status")
  @PostMapping
  public ResponseEntity<LoanApplicationResponse> create(
      @AuthenticationPrincipal final Object principal,
      @Valid @RequestBody final CreateLoanApplicationRequest request) {

    final LoanApplication application =
        loanApplicationService.createApplication(request, trustedTenant(principal));
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(LoanApplicationResponse.from(application));
  }

  @Operation(summary = "Retrieve all loan applications for the tenant")
  @GetMapping
  public List<LoanApplicationResponse> getAll(
      @AuthenticationPrincipal final Object principal,
      @RequestParam(defaultValue = "0") final int page,
      @RequestParam(defaultValue = "50") final int size,
      @RequestParam(required = false) final LoanApplicationStatus status) {

    return loanApplicationService
        .getAllApplications(trustedTenant(principal), page, size, status)
        .stream()
        .map(
            app -> {
              try {
                final String applicantName =
                    loanApplicationService.getProfileOrThrow(app).getFullName();
                final String currentStage = approvalWorkflowService.getCurrentStageOrNull(app);
                return LoanApplicationResponse.from(app, applicantName, null, null, currentStage);
              } catch (Exception e) {
                return LoanApplicationResponse.from(app);
              }
            })
        .toList();
  }

  @Operation(summary = "Retrieve a loan application by its reference")
  @GetMapping("/{applicationRef}")
  public LoanApplicationResponse getByRef(
      @AuthenticationPrincipal final Object principal,
      @PathVariable @ValidApplicationRef final String applicationRef) {

    return LoanApplicationResponse.from(
        loanApplicationService.getApplicationOrThrow(applicationRef, trustedTenant(principal)));
  }

  @Operation(summary = "Retrieve detailed loan application for staff view")
  @GetMapping("/{applicationRef}/staff-detail")
  public StaffApplicationDetailResponse getStaffDetail(
      @AuthenticationPrincipal final Object principal,
      @PathVariable @ValidApplicationRef final String applicationRef) {

    return loanApplicationService.getStaffDetail(applicationRef, trustedTenant(principal));
  }

  @Operation(summary = "Submit a DRAFT application: DRAFT -> SUBMITTED")
  @PostMapping("/{applicationRef}/submit")
  public LoanApplicationResponse submit(
      @AuthenticationPrincipal final Object principal,
      @PathVariable @ValidApplicationRef final String applicationRef) {

    return LoanApplicationResponse.from(
        loanApplicationService.submit(applicationRef, trustedTenant(principal)));
  }

  @Operation(
      summary =
          "Move a SUBMITTED or REFERRED application into review: -> UNDER_REVIEW, "
              + "triggers credit scoring")
  @PostMapping("/{applicationRef}/start-review")
  @PreAuthorize("hasRole('STAFF')")
  public LoanApplicationResponse startReview(
      @AuthenticationPrincipal final Object principal,
      @PathVariable @ValidApplicationRef final String applicationRef) {

    return LoanApplicationResponse.from(
        loanApplicationService.moveToUnderReview(applicationRef, trustedTenant(principal)));
  }

  @Operation(summary = "Retrieve the computed credit score for an application")
  @GetMapping("/{applicationRef}/credit-score")
  public CreditScoreResponse getCreditScore(
      @AuthenticationPrincipal final Object principal,
      @PathVariable @ValidApplicationRef final String applicationRef) {

    final LoanApplication application =
        loanApplicationService.getApplicationOrThrow(applicationRef, trustedTenant(principal));

    return creditScoringService
        .findExistingScore(application)
        .map(CreditScoreResponse::from)
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "No credit score computed yet for application ["
                        + applicationRef
                        + "] — call /start-review first."));
  }

  private String trustedTenant(final Object principal) {
    if (principal instanceof StaffPrincipal staffPrincipal) {
      return staffPrincipal.getTenantId();
    }
    if (principal instanceof String) {
      return fineractProperties.getTenantId();
    }
    throw new org.springframework.security.access.AccessDeniedException(
        "Authenticated tenant identity is unavailable");
  }
}
