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

import jakarta.annotation.PostConstruct;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.los.bridge.dto.FineractClientDetailsResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanApplicationTemplateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanCreateRequest;
import org.apache.fineract.los.bridge.dto.FineractLoanCreateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanDetailsResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanProductResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanProductTemplateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanRequest;
import org.apache.fineract.los.bridge.dto.FineractLoanResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanTransactionResponse;
import org.apache.fineract.los.exception.FineractErrorClassification;
import org.apache.fineract.los.exception.FineractIntegrationException;
import org.apache.fineract.los.exception.FineractRetrySafety;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Mock {@link FineractLoanApiClient} implementation — simulates the complete Fineract loan
 * lifecycle without calling a real Fineract instance.
 *
 * <p>Enabled only when {@code los.fineract.mock-enabled=true} in a dev or test profile.
 *
 * <p>Allocates fake {@code loanId} values from the shared PostgreSQL sequence, so allocations
 * remain unique across adapter instances and application restarts. This supports demonstrating the
 * complete loan lifecycle without a running Fineract dependency.
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "los.fineract", name = "mock-enabled", havingValue = "true")
public class MockFineractLoanApiClient implements FineractLoanApiClient {

  public enum FailurePoint {
    NONE,
    AFTER_CREATE,
    AFTER_APPROVAL,
    AFTER_DISBURSEMENT
  }

  public enum EvidenceMode {
    NORMAL,
    MISSING,
    DUPLICATE,
    MISMATCHED_AMOUNT,
    MISMATCHED_LOAN,
    REVERSED
  }

  private static final long MOCK_OFFICE_ID = 1L;
  private final JdbcTemplate jdbcTemplate;
  private final Map<Long, FineractLoanDetailsResponse> mockLoans = new ConcurrentHashMap<>();
  private final AtomicInteger createPostCount = new AtomicInteger();
  private final AtomicInteger approvePostCount = new AtomicInteger();
  private final AtomicInteger disbursePostCount = new AtomicInteger();
  private final AtomicReference<FailurePoint> failurePoint =
      new AtomicReference<>(FailurePoint.NONE);
  private volatile EvidenceMode evidenceMode = EvidenceMode.NORMAL;

  public void resetScenario() {
    mockLoans.clear();
    createPostCount.set(0);
    approvePostCount.set(0);
    disbursePostCount.set(0);
    failurePoint.set(FailurePoint.NONE);
    evidenceMode = EvidenceMode.NORMAL;
  }

  public void failAfter(final FailurePoint point) {
    failurePoint.set(point);
  }

  public void setEvidenceMode(final EvidenceMode mode) {
    evidenceMode = mode;
  }

  public int getCreatePostCount() {
    return createPostCount.get();
  }

  public int getApprovePostCount() {
    return approvePostCount.get();
  }

  public int getDisbursePostCount() {
    return disbursePostCount.get();
  }

  public MockFineractLoanApiClient(final JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @PostConstruct
  void logMockActivation() {
    log.warn(
        "MOCK FINERACT ADAPTER ACTIVE: no real Fineract operations will be performed; "
            + "loan IDs and lifecycle responses are simulated.");
  }

  @Override
  public FineractLoanCreateResponse createLoan(final FineractLoanCreateRequest request) {
    createPostCount.incrementAndGet();
    final Long fakeLoanId =
        jdbcTemplate.queryForObject("SELECT nextval('mock_fineract_loan_id_seq')", Long.class);

    log.warn("MOCK Fineract loan creation response. mockLoanId={}", fakeLoanId);

    final FineractLoanDetailsResponse loan = new FineractLoanDetailsResponse();
    loan.setId(fakeLoanId);
    loan.setClientId(request.getClientId());
    loan.setLoanProductId(request.getProductId());
    loan.setPrincipal(request.getPrincipal());
    loan.setExternalId(request.getExternalId());
    loan.setLoanTermFrequency(request.getLoanTermFrequency());
    loan.setLoanTermFrequencyType(codeValue(request.getLoanTermFrequencyType()));
    loan.setNumberOfRepayments(request.getNumberOfRepayments());
    loan.setRepaymentEvery(request.getRepaymentEvery());
    loan.setRepaymentFrequencyType(codeValue(request.getRepaymentFrequencyType()));
    loan.setInterestRatePerPeriod(request.getInterestRatePerPeriod());
    loan.setInterestRateFrequencyType(codeValue(request.getInterestRateFrequencyType()));
    loan.setAmortizationType(codeValue(request.getAmortizationType()));
    loan.setInterestType(codeValue(request.getInterestType()));
    loan.setInterestCalculationPeriodType(codeValue(request.getInterestCalculationPeriodType()));
    loan.setTransactionProcessingStrategyCode(request.getTransactionProcessingStrategyCode());
    final org.apache.fineract.los.bridge.dto.FineractCurrencyData currency =
        new org.apache.fineract.los.bridge.dto.FineractCurrencyData();
    currency.setCode(request.getCurrencyCode());
    currency.setDecimalPlaces(request.getDigitsAfterDecimal());
    currency.setInMultiplesOf(
        request.getInMultiplesOf() == null ? null : request.getInMultiplesOf().longValue());
    loan.setCurrency(currency);
    loan.setStatus(
        status("loanStatusType.submitted.and.pending.approval", "Submitted and pending approval"));
    loan.setTransactions(new ArrayList<>());
    mockLoans.put(fakeLoanId, loan);
    failAfterSideEffect(
        FailurePoint.AFTER_CREATE, FineractIntegrationException.Operation.CREATE_LOAN);

    return FineractLoanCreateResponse.builder()
        .officeId(MOCK_OFFICE_ID)
        .clientId(request.getClientId())
        .loanId(fakeLoanId)
        .resourceId(fakeLoanId)
        .build();
  }

  @Override
  public FineractLoanResponse approveLoan(final Long loanId, final FineractLoanRequest request) {
    approvePostCount.incrementAndGet();
    log.warn(
        "MOCK Fineract loan approval response. loanId={} approvedOnDate={}",
        loanId,
        request.getApprovedOnDate());

    final FineractLoanDetailsResponse loan = mockLoans.get(loanId);
    if (loan != null) {
      loan.setStatus(status("loanStatusType.approved", "Approved"));
    }
    failAfterSideEffect(
        FailurePoint.AFTER_APPROVAL, FineractIntegrationException.Operation.APPROVE_LOAN);
    return FineractLoanResponse.builder().loanId(loanId).resourceId(loanId).build();
  }

  @Override
  public FineractLoanResponse disburseLoan(final Long loanId, final FineractLoanRequest request) {
    disbursePostCount.incrementAndGet();
    log.warn(
        "MOCK Fineract loan disbursement response. loanId={} actualDisbursementDate={}",
        loanId,
        request.getActualDisbursementDate());

    final FineractLoanDetailsResponse loan = mockLoans.get(loanId);
    if (loan != null) {
      loan.setStatus(status("loanStatusType.active", "Active"));
      if (evidenceMode == EvidenceMode.MISMATCHED_LOAN) {
        loan.setClientId(loan.getClientId() + 1);
      }
      if (evidenceMode != EvidenceMode.MISSING) {
        final FineractLoanTransactionResponse transaction = new FineractLoanTransactionResponse();
        transaction.setId(loanId);
        transaction.setAmount(
            evidenceMode == EvidenceMode.MISMATCHED_AMOUNT
                ? request.getTransactionAmount().add(java.math.BigDecimal.ONE)
                : request.getTransactionAmount());
        transaction.setExternalId(request.getExternalId());
        final LocalDate disbursementDate =
            LocalDate.parse(
                request.getActualDisbursementDate(),
                DateTimeFormatter.ofPattern("dd MMMM yyyy", Locale.ENGLISH));
        transaction.setDate(
            List.of(
                disbursementDate.getYear(),
                disbursementDate.getMonthValue(),
                disbursementDate.getDayOfMonth()));
        transaction.setType(status("loanTransactionType.disbursement", "Disbursement"));
        transaction.getType().setDisbursement(true);
        if (evidenceMode == EvidenceMode.REVERSED) {
          transaction.setManuallyReversed(true);
          transaction.setReversedOnDate(transaction.getDate());
        }
        loan.getTransactions().add(transaction);
        if (evidenceMode == EvidenceMode.DUPLICATE) {
          final FineractLoanTransactionResponse duplicate = new FineractLoanTransactionResponse();
          duplicate.setId(loanId + 1);
          duplicate.setAmount(transaction.getAmount());
          duplicate.setExternalId(request.getExternalId() + "-duplicate");
          duplicate.setDate(transaction.getDate());
          duplicate.setType(status("loanTransactionType.disbursement", "Disbursement"));
          duplicate.getType().setDisbursement(true);
          loan.getTransactions().add(duplicate);
        }
      }
    }
    failAfterSideEffect(
        FailurePoint.AFTER_DISBURSEMENT, FineractIntegrationException.Operation.DISBURSE_LOAN);
    return FineractLoanResponse.builder().loanId(loanId).resourceId(loanId).build();
  }

  @Override
  public FineractLoanProductResponse getLoanProductById(final Long productId) {
    final FineractLoanProductResponse product = new FineractLoanProductResponse();
    product.setId(productId);
    product.setCurrency(mockCurrency());
    product.setMinPrincipal(new java.math.BigDecimal("1"));
    product.setMaxPrincipal(new java.math.BigDecimal("1000000"));
    product.setMinLoanTermFrequency(1);
    product.setMaxLoanTermFrequency(120);
    product.setLoanTermFrequencyType(codeValue(2));
    product.setRepaymentEvery(1);
    product.setNumberOfRepayments(12);
    product.setRepaymentFrequencyType(codeValue(2));
    product.setInterestRatePerPeriod(new java.math.BigDecimal("12"));
    product.setInterestRateFrequencyType(codeValue(2));
    product.setAmortizationType(codeValue(1));
    product.setInterestType(codeValue(0));
    product.setInterestCalculationPeriodType(codeValue(1));
    product.setTransactionProcessingStrategyCode("mifos-standard-strategy");
    product.setIsInterestRecalculationEnabled(false);
    product.setMultiDisburseLoan(false);
    return product;
  }

  @Override
  public FineractClientDetailsResponse getClientById(final Long clientId) {
    final FineractClientDetailsResponse response = new FineractClientDetailsResponse();
    response.setId(clientId);
    response.setDisplayName("Mock client " + clientId);
    response.setActive(true);
    return response;
  }

  @Override
  public FineractLoanProductTemplateResponse getLoanProductTemplate() {
    return new FineractLoanProductTemplateResponse();
  }

  @Override
  public FineractLoanApplicationTemplateResponse getLoanApplicationTemplate(
      final Long clientId, final Long productId) {
    final FineractLoanApplicationTemplateResponse template =
        new FineractLoanApplicationTemplateResponse();
    template.setClientId(clientId);
    template.setProductId(productId);
    template.setCurrency(mockCurrency());
    template.setMinPrincipal(new java.math.BigDecimal("1"));
    template.setMaxPrincipal(new java.math.BigDecimal("1000000"));
    template.setMinLoanTermFrequency(1);
    template.setMaxLoanTermFrequency(120);
    template.setLoanTermFrequencyType(codeValue(2));
    template.setRepaymentEvery(1);
    template.setNumberOfRepayments(12);
    template.setRepaymentFrequencyType(codeValue(2));
    template.setInterestRatePerPeriod(new java.math.BigDecimal("12"));
    template.setInterestRateFrequencyType(codeValue(2));
    template.setAmortizationType(codeValue(1));
    template.setInterestType(codeValue(0));
    template.setInterestCalculationPeriodType(codeValue(1));
    template.setTransactionProcessingStrategyCode("mifos-standard-strategy");
    template.setIsInterestRecalculationEnabled(false);
    return template;
  }

  @Override
  public FineractLoanDetailsResponse getLoan(final Long loanId) {
    final FineractLoanDetailsResponse loan = mockLoans.get(loanId);
    if (loan == null) {
      throw new IllegalArgumentException("No mock loan exists for the requested ID");
    }
    return loan;
  }

  @Override
  public Optional<FineractLoanDetailsResponse> getLoanByExternalReference(
      final String externalReference) {
    return mockLoans.values().stream()
        .filter(loan -> externalReference.equals(loan.getExternalId()))
        .findFirst();
  }

  @Override
  public List<FineractLoanTransactionResponse> getLoanTransactions(final Long loanId) {
    return List.copyOf(getLoan(loanId).getTransactions());
  }

  @Override
  public Optional<FineractLoanTransactionResponse> getLoanTransactionByExternalId(
      final Long loanId, final String externalTransactionId) {
    return getLoan(loanId).getTransactions().stream()
        .filter(transaction -> externalTransactionId.equals(transaction.getExternalId()))
        .findFirst();
  }

  private static org.apache.fineract.los.bridge.dto.FineractCodeValue status(
      final String code, final String value) {
    final org.apache.fineract.los.bridge.dto.FineractCodeValue status =
        new org.apache.fineract.los.bridge.dto.FineractCodeValue();
    status.setCode(code);
    status.setValue(value);
    return status;
  }

  private void failAfterSideEffect(
      final FailurePoint point, final FineractIntegrationException.Operation operation) {
    if (failurePoint.compareAndSet(point, FailurePoint.NONE)) {
      throw new FineractIntegrationException(
          operation,
          504,
          FineractErrorClassification.TIMEOUT,
          "MOCK_TIMEOUT",
          null,
          FineractRetrySafety.RECONCILE_BEFORE_RETRY,
          new java.util.concurrent.TimeoutException("Simulated mock response timeout"));
    }
  }

  private static org.apache.fineract.los.bridge.dto.FineractCodeValue codeValue(final Integer id) {
    final org.apache.fineract.los.bridge.dto.FineractCodeValue value =
        new org.apache.fineract.los.bridge.dto.FineractCodeValue();
    value.setId(id == null ? null : id.longValue());
    return value;
  }

  private static org.apache.fineract.los.bridge.dto.FineractCurrencyData mockCurrency() {
    final org.apache.fineract.los.bridge.dto.FineractCurrencyData currency =
        new org.apache.fineract.los.bridge.dto.FineractCurrencyData();
    currency.setCode("USD");
    currency.setDecimalPlaces(2);
    currency.setInMultiplesOf(1L);
    return currency;
  }
}
