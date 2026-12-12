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

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.apache.fineract.los.bridge.dto.FineractCodeValue;
import org.apache.fineract.los.bridge.dto.FineractLoanApplicationTemplateResponse;
import org.apache.fineract.los.bridge.dto.FineractLoanCreateRequest;
import org.apache.fineract.los.bridge.dto.FineractLoanProductResponse;
import org.apache.fineract.los.domain.LoanApplication;

/** Resolves only product/template-sourced values and rejects incompatible approved terms. */
public final class LoanProductTermsValidator {

  private static final DateTimeFormatter FINERACT_DATE_FORMAT =
      DateTimeFormatter.ofPattern("dd MMMM yyyy", Locale.ENGLISH);
  private static final long MONTHS_CODE = 2L;

  private LoanProductTermsValidator() {}

  public static ValidatedLoanTermsSnapshot validate(
      final LoanApplication application,
      final Long clientId,
      final String externalReference,
      final FineractLoanProductResponse product,
      final FineractLoanApplicationTemplateResponse template) {
    require(
        application != null && clientId != null,
        "Approved application and Fineract client are required");
    require(
        product != null && template != null,
        "Fineract product and client/product template are required");
    require(
        product.getId() != null && product.getId().equals(application.getFineractLoanProductId()),
        "Selected loan product ID does not match the application");
    require(
        template.getClientId() != null && template.getClientId().equals(clientId),
        "Loan template client ID does not match the linked client");
    require(
        template.getProductId() != null && template.getProductId().equals(product.getId()),
        "Loan template product ID does not match the selected product");
    require(
        application.getRequestedAmount() != null && application.getRequestedAmount().signum() > 0,
        "Approved principal must be positive");
    require(
        application.getTenorMonths() != null && application.getTenorMonths() > 0,
        "Approved tenor in months is required");

    final String currency = product.getCurrency() == null ? null : product.getCurrency().getCode();
    final String templateCurrency =
        template.getCurrency() == null ? null : template.getCurrency().getCode();
    require(
        currency != null && templateCurrency != null,
        "Product and loan template must provide currency");
    require(
        currency.equalsIgnoreCase(application.getCurrency())
            && currency.equalsIgnoreCase(templateCurrency),
        "Application currency does not match the Fineract product and template currency");
    require(
        product.getCurrency().getDecimalPlaces() != null
            && product.getCurrency().getInMultiplesOf() != null,
        "Product currency precision and rounding multiple are required");
    require(
        template.getCurrency().getDecimalPlaces() != null
            && template.getCurrency().getInMultiplesOf() != null,
        "Loan template currency precision and rounding multiple are required");
    require(
        product.getCurrency().getDecimalPlaces().equals(template.getCurrency().getDecimalPlaces())
            && product
                .getCurrency()
                .getInMultiplesOf()
                .equals(template.getCurrency().getInMultiplesOf()),
        "Product and loan template currency precision disagree");
    final int currencyScale = product.getCurrency().getDecimalPlaces();
    require(
        application.getRequestedAmount().stripTrailingZeros().scale() <= currencyScale,
        "Approved principal has more fractional digits than the product currency supports");
    final long currencyMultiple = product.getCurrency().getInMultiplesOf();
    require(
        currencyMultiple <= Integer.MAX_VALUE,
        "Product currency rounding multiple is outside the supported range");
    if (currencyMultiple > 0) {
      require(
          application.getRequestedAmount().remainder(BigDecimal.valueOf(currencyMultiple)).signum()
              == 0,
          "Approved principal does not match the product currency rounding multiple");
    }

    validateBounds(
        application.getRequestedAmount(),
        product.getMinPrincipal(),
        product.getMaxPrincipal(),
        "principal");
    validateBounds(
        application.getRequestedAmount(),
        template.getMinPrincipal(),
        template.getMaxPrincipal(),
        "template principal");
    validateBounds(
        BigDecimal.valueOf(application.getTenorMonths()),
        product.getMinLoanTermFrequency() == null
            ? null
            : BigDecimal.valueOf(product.getMinLoanTermFrequency()),
        product.getMaxLoanTermFrequency() == null
            ? null
            : BigDecimal.valueOf(product.getMaxLoanTermFrequency()),
        "product tenor");
    validateBounds(
        BigDecimal.valueOf(application.getTenorMonths()),
        template.getMinLoanTermFrequency() == null
            ? null
            : BigDecimal.valueOf(template.getMinLoanTermFrequency()),
        template.getMaxLoanTermFrequency() == null
            ? null
            : BigDecimal.valueOf(template.getMaxLoanTermFrequency()),
        "template tenor");

    final Integer termType =
        compatibleId(
            product.getLoanTermFrequencyType(),
            template.getLoanTermFrequencyType(),
            false,
            "loan term frequency type");
    require(
        termType != null && termType.longValue() == MONTHS_CODE,
        "Only products whose loan term is expressed in months can be disbursed from the approved LOS tenor");
    final boolean repaymentEveryOverride =
        product.getAllowAttributeOverrides() != null
            && Boolean.TRUE.equals(product.getAllowAttributeOverrides().getRepaymentEvery());
    final Integer repaymentEvery =
        compatibleInteger(
            product.getRepaymentEvery(),
            template.getRepaymentEvery(),
            repaymentEveryOverride,
            "repayment interval");
    final Integer repaymentFrequencyType =
        compatibleId(
            product.getRepaymentFrequencyType(),
            template.getRepaymentFrequencyType(),
            false,
            "repayment frequency type");
    require(
        repaymentEvery != null && repaymentEvery > 0,
        "Product/template repayment interval is required");
    require(
        repaymentFrequencyType != null && repaymentFrequencyType.longValue() == MONTHS_CODE,
        "Only monthly repayment schedules are supported by the approved LOS tenor");
    require(
        application.getTenorMonths() % repaymentEvery == 0,
        "Approved tenor is not an exact multiple of the product repayment interval");
    final int calculatedRepayments = application.getTenorMonths() / repaymentEvery;
    final Integer repayments =
        template.getNumberOfRepayments() != null
            ? template.getNumberOfRepayments()
            : product.getNumberOfRepayments();
    require(
        repayments != null,
        "Product/client template must explicitly define a repayment count; LOS will not invent a schedule");
    require(
        repayments == calculatedRepayments,
        "Product/template repayment count does not match the approved tenor and repayment interval");
    validateCountBounds(
        repayments,
        product.getMinNumberOfRepayments(),
        product.getMaxNumberOfRepayments(),
        "product repayment count");
    validateCountBounds(
        repayments,
        template.getMinNumberOfRepayments(),
        template.getMaxNumberOfRepayments(),
        "template repayment count");

    final BigDecimal rate =
        template.getInterestRatePerPeriod() != null
            ? template.getInterestRatePerPeriod()
            : product.getInterestRatePerPeriod();
    require(
        rate != null,
        "Product/template interest rate is missing; no financial default is substituted");
    validateBounds(
        rate,
        product.getMinInterestRatePerPeriod(),
        product.getMaxInterestRatePerPeriod(),
        "product interest rate");
    validateBounds(
        rate,
        template.getMinInterestRatePerPeriod(),
        template.getMaxInterestRatePerPeriod(),
        "template interest rate");
    final Integer rateFrequency =
        compatibleId(
            product.getInterestRateFrequencyType(),
            template.getInterestRateFrequencyType(),
            false,
            "interest rate frequency");
    final var overrides = product.getAllowAttributeOverrides();
    final Integer amortization =
        compatibleId(
            product.getAmortizationType(),
            template.getAmortizationType(),
            overrides != null && Boolean.TRUE.equals(overrides.getAmortizationType()),
            "amortization type");
    final Integer interestType =
        compatibleId(
            product.getInterestType(),
            template.getInterestType(),
            overrides != null && Boolean.TRUE.equals(overrides.getInterestType()),
            "interest type");
    final Integer calculationPeriod =
        compatibleId(
            product.getInterestCalculationPeriodType(),
            template.getInterestCalculationPeriodType(),
            overrides != null && Boolean.TRUE.equals(overrides.getInterestCalculationPeriodType()),
            "interest calculation period");
    require(
        rateFrequency != null
            && amortization != null
            && interestType != null
            && calculationPeriod != null,
        "Required product interest settings are missing");
    final String strategy =
        compatibleString(
            product.getTransactionProcessingStrategyCode(),
            template.getTransactionProcessingStrategyCode(),
            overrides != null
                && Boolean.TRUE.equals(overrides.getTransactionProcessingStrategyCode()),
            "transaction processing strategy");
    require(
        strategy != null && !strategy.isBlank(),
        "Product/template transaction processing strategy is missing");
    require(
        !Boolean.TRUE.equals(product.getIsInterestRecalculationEnabled())
            && !Boolean.TRUE.equals(template.getIsInterestRecalculationEnabled()),
        "Interest-recalculation products require additional approved configuration that this LOS does not currently capture");
    require(
        !Boolean.TRUE.equals(product.getMultiDisburseLoan()),
        "Multi-disbursement products require a disbursement schedule that this LOS does not currently capture");

    require(
        application.getExpectedDisbursementDate() != null,
        "An approved expected disbursement date is required");
    require(
        application.getSubmittedOnDate() != null,
        "The persisted submission date is required before Fineract loan creation");
    final String expectedDisbursementDate =
        application.getExpectedDisbursementDate().format(FINERACT_DATE_FORMAT);
    final String submittedOnDate = application.getSubmittedOnDate().format(FINERACT_DATE_FORMAT);
    return new ValidatedLoanTermsSnapshot(
        externalReference,
        product.getId(),
        application.getRequestedAmount(),
        currency.toUpperCase(Locale.ROOT),
        product.getCurrency().getDecimalPlaces(),
        product.getCurrency().getInMultiplesOf().intValue(),
        application.getTenorMonths(),
        application.getTenorMonths(),
        termType,
        repayments,
        repaymentEvery,
        repaymentFrequencyType,
        rate,
        rateFrequency,
        amortization,
        interestType,
        calculationPeriod,
        strategy,
        expectedDisbursementDate,
        submittedOnDate);
  }

  public static FineractLoanCreateRequest toRequest(
      final ValidatedLoanTermsSnapshot snapshot,
      final Long clientId,
      final String locale,
      final String dateFormat) {
    return FineractLoanCreateRequest.builder()
        .clientId(clientId)
        .productId(snapshot.productId())
        .externalId(snapshot.externalReference())
        .currencyCode(snapshot.currency())
        .digitsAfterDecimal(snapshot.digitsAfterDecimal())
        .inMultiplesOf(snapshot.inMultiplesOf())
        .principal(snapshot.principal())
        .loanTermFrequency(snapshot.loanTermFrequency())
        .loanTermFrequencyType(snapshot.loanTermFrequencyType())
        .numberOfRepayments(snapshot.numberOfRepayments())
        .repaymentEvery(snapshot.repaymentEvery())
        .repaymentFrequencyType(snapshot.repaymentFrequencyType())
        .interestRatePerPeriod(snapshot.interestRatePerPeriod())
        .interestRateFrequencyType(snapshot.interestRateFrequencyType())
        .amortizationType(snapshot.amortizationType())
        .interestType(snapshot.interestType())
        .interestCalculationPeriodType(snapshot.interestCalculationPeriodType())
        .transactionProcessingStrategyCode(snapshot.transactionProcessingStrategyCode())
        .expectedDisbursementDate(snapshot.expectedDisbursementDate())
        .submittedOnDate(snapshot.submittedOnDate())
        .locale(locale)
        .dateFormat(dateFormat)
        .build();
  }

  private static Integer compatibleId(
      final FineractCodeValue product,
      final FineractCodeValue template,
      final boolean overrideAllowed,
      final String field) {
    return compatibleInteger(
        product == null || product.getId() == null ? null : product.getId().intValue(),
        template == null || template.getId() == null ? null : template.getId().intValue(),
        overrideAllowed,
        field);
  }

  private static Integer compatibleInteger(
      final Integer product, final Integer template, final String field) {
    return compatibleInteger(product, template, false, field);
  }

  private static Integer compatibleInteger(
      final Integer product,
      final Integer template,
      final boolean overrideAllowed,
      final String field) {
    if (product != null && template != null && !product.equals(template) && !overrideAllowed) {
      throw new IllegalArgumentException("Product and client template disagree on " + field);
    }
    return template != null ? template : product;
  }

  private static String compatibleString(
      final String product,
      final String template,
      final boolean overrideAllowed,
      final String field) {
    if (product != null && template != null && !product.equals(template) && !overrideAllowed) {
      throw new IllegalArgumentException("Product and client template disagree on " + field);
    }
    return template != null ? template : product;
  }

  private static void validateBounds(
      final BigDecimal value,
      final BigDecimal minimum,
      final BigDecimal maximum,
      final String field) {
    if (minimum != null && value.compareTo(minimum) < 0) {
      throw new IllegalArgumentException(field + " is below the product minimum");
    }
    if (maximum != null && value.compareTo(maximum) > 0) {
      throw new IllegalArgumentException(field + " is above the product maximum");
    }
  }

  private static void validateCountBounds(
      final Integer value, final Integer minimum, final Integer maximum, final String field) {
    validateBounds(
        BigDecimal.valueOf(value),
        minimum == null ? null : BigDecimal.valueOf(minimum),
        maximum == null ? null : BigDecimal.valueOf(maximum),
        field);
  }

  private static void require(final boolean condition, final String message) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
  }
}
