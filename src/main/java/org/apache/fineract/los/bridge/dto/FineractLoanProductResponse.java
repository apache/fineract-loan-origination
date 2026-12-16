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
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.fineract.los.bridge.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Product values used to compare requested terms with the selected Fineract product. */
@Getter
@Setter
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class FineractLoanProductResponse {

  private Long id;
  private String name;
  private FineractCurrencyData currency;
  private BigDecimal principal;
  private BigDecimal minPrincipal;
  private BigDecimal maxPrincipal;
  private Integer loanTermFrequency;
  private FineractCodeValue loanTermFrequencyType;
  private Integer minLoanTermFrequency;
  private Integer maxLoanTermFrequency;
  private Integer numberOfRepayments;
  private Integer minNumberOfRepayments;
  private Integer maxNumberOfRepayments;
  private Integer repaymentEvery;
  private FineractCodeValue repaymentFrequencyType;
  private BigDecimal interestRatePerPeriod;
  private BigDecimal minInterestRatePerPeriod;
  private BigDecimal maxInterestRatePerPeriod;
  private FineractCodeValue interestRateFrequencyType;
  private FineractCodeValue amortizationType;
  private FineractCodeValue interestType;
  private FineractCodeValue interestCalculationPeriodType;
  private String transactionProcessingStrategyCode;
  private Long transactionProcessingStrategyId;
  private Boolean isInterestRecalculationEnabled;
  private Boolean multiDisburseLoan;
  private FineractInterestRecalculationData interestRecalculationData;
  private FineractLoanAttributeOverrides allowAttributeOverrides;
}
