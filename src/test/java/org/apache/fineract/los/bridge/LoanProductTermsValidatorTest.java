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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.apache.fineract.los.bridge.dto.FineractCodeValue;
import org.apache.fineract.los.bridge.dto.FineractCurrencyData;
import org.apache.fineract.los.bridge.dto.FineractLoanApplicationTemplateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanProductResponse;
import org.apache.fineract.los.domain.LoanApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoanProductTermsValidatorTest {

  private LoanApplication application;
  private FineractLoanProductResponse product;
  private FineractLoanApplicationTemplateResponse template;

  @BeforeEach
  void setUp() {
    application = new LoanApplication();
    application.setStatus(org.apache.fineract.los.domain.enums.LoanApplicationStatus.DRAFT);
    application.setFineractLoanProductId(7L);
    application.setRequestedAmount(new BigDecimal("500.00"));
    application.setCurrency("USD");
    application.setTenorMonths(12);
    application.setExpectedDisbursementDate(LocalDate.of(2026, 12, 20));
    application.setStatus(org.apache.fineract.los.domain.enums.LoanApplicationStatus.SUBMITTED);
    application.setSubmittedAt(LocalDateTime.of(2026, 12, 1, 10, 0));
    application.setStatus(org.apache.fineract.los.domain.enums.LoanApplicationStatus.APPROVED);

    product = new FineractLoanProductResponse();
    product.setId(7L);
    product.setCurrency(currency());
    product.setMinPrincipal(new BigDecimal("100"));
    product.setMaxPrincipal(new BigDecimal("5000"));
    product.setMinLoanTermFrequency(3);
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
    product.setTransactionProcessingStrategyCode("configured-strategy");
    product.setIsInterestRecalculationEnabled(false);
    product.setMultiDisburseLoan(false);

    template = new FineractLoanApplicationTemplateResponse();
    template.setClientId(23L);
    template.setProductId(7L);
    template.setCurrency(currency());
    template.setMinPrincipal(new BigDecimal("100"));
    template.setMaxPrincipal(new BigDecimal("5000"));
    template.setMinLoanTermFrequency(3);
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
    template.setTransactionProcessingStrategyCode("configured-strategy");
  }

  @Test
  void resolvesCreateTermsOnlyFromApplicationAndSelectedProductTemplate() {
    final ValidatedLoanTermsSnapshot snapshot =
        LoanProductTermsValidator.validate(application, 23L, "LOS-stable-id", product, template);
    final var request = LoanProductTermsValidator.toRequest(snapshot, 23L, "en", "dd MMMM yyyy");

    assertThat(request.getClientId()).isEqualTo(23L);
    assertThat(request.getProductId()).isEqualTo(7L);
    assertThat(request.getExternalId()).isEqualTo("LOS-stable-id");
    assertThat(request.getPrincipal()).isEqualByComparingTo("500.00");
    assertThat(request.getCurrencyCode()).isEqualTo("USD");
    assertThat(request.getDigitsAfterDecimal()).isEqualTo(2);
    assertThat(request.getInMultiplesOf()).isEqualTo(1);
    assertThat(request.getLoanTermFrequency()).isEqualTo(12);
    assertThat(request.getNumberOfRepayments()).isEqualTo(12);
    assertThat(request.getInterestRatePerPeriod()).isEqualByComparingTo("2.5");
    assertThat(request.getTransactionProcessingStrategyCode()).isEqualTo("configured-strategy");
  }

  @Test
  void rejectsCurrencyPrincipalAndTenorBeforeCreate() {
    application.setCurrency("EUR");
    assertThatThrownBy(
            () ->
                LoanProductTermsValidator.validate(application, 23L, "LOS-ref", product, template))
        .hasMessageContaining("currency");

    application.setCurrency("USD");
    application.setRequestedAmount(new BigDecimal("50"));
    assertThatThrownBy(
            () ->
                LoanProductTermsValidator.validate(application, 23L, "LOS-ref", product, template))
        .hasMessageContaining("minimum");

    application.setRequestedAmount(new BigDecimal("500"));
    application.setTenorMonths(2);
    assertThatThrownBy(
            () ->
                LoanProductTermsValidator.validate(application, 23L, "LOS-ref", product, template))
        .hasMessageContaining("minimum");
  }

  @Test
  void rejectsMissingInterestAndOutOfProductRangeTemplateValueWithoutDefaults() {
    product.setInterestRatePerPeriod(null);
    template.setInterestRatePerPeriod(null);
    assertThatThrownBy(
            () ->
                LoanProductTermsValidator.validate(application, 23L, "LOS-ref", product, template))
        .hasMessageContaining("interest rate is missing");

    product.setInterestRatePerPeriod(new BigDecimal("2.5"));
    template.setInterestRatePerPeriod(new BigDecimal("3"));
    product.setMinInterestRatePerPeriod(new BigDecimal("1"));
    product.setMaxInterestRatePerPeriod(new BigDecimal("2.8"));
    assertThatThrownBy(
            () ->
                LoanProductTermsValidator.validate(application, 23L, "LOS-ref", product, template))
        .hasMessageContaining("above the product maximum");
  }

  @Test
  void rejectsUnsupportedConditionalProductRequirements() {
    product.setIsInterestRecalculationEnabled(true);
    assertThatThrownBy(
            () ->
                LoanProductTermsValidator.validate(application, 23L, "LOS-ref", product, template))
        .hasMessageContaining("Interest-recalculation");

    product.setIsInterestRecalculationEnabled(false);
    product.setMultiDisburseLoan(true);
    assertThatThrownBy(
            () ->
                LoanProductTermsValidator.validate(application, 23L, "LOS-ref", product, template))
        .hasMessageContaining("Multi-disbursement");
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
}
