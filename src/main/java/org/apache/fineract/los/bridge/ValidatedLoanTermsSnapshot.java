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

/** Approved, non-PII loan terms frozen before the first financial POST. */
public record ValidatedLoanTermsSnapshot(
    String externalReference,
    Long productId,
    BigDecimal principal,
    String currency,
    Integer digitsAfterDecimal,
    Integer inMultiplesOf,
    Integer tenorMonths,
    Integer loanTermFrequency,
    Integer loanTermFrequencyType,
    Integer numberOfRepayments,
    Integer repaymentEvery,
    Integer repaymentFrequencyType,
    BigDecimal interestRatePerPeriod,
    Integer interestRateFrequencyType,
    Integer amortizationType,
    Integer interestType,
    Integer interestCalculationPeriodType,
    String transactionProcessingStrategyCode,
    String expectedDisbursementDate,
    String submittedOnDate) {}
