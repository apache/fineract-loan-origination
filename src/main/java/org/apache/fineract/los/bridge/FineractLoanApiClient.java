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

import java.util.List;
import java.util.Optional;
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

/**
 * Adapter boundary between the LOS disbursement bridge and Apache Fineract's core REST API.
 *
 * <p>Exactly one implementation is active at runtime, selected via {@code
 * los.fineract.mock-enabled}:
 *
 * <p>{@link RestFineractLoanApiClient} — calls a real Fineract instance's loan APIs {@link
 * MockFineractLoanApiClient} — returns simulated responses for the full loan lifecycle
 *
 * <p>{@code DisbursementBridgeService} depends only on this interface — swapping implementations
 * requires no change to calling code, satisfying the "bridge isolated behind an interface" risk
 * mitigation in the proposal.
 *
 * <p>Fineract loan lifecycle operations:
 *
 * <p>{@link #createLoan} — POST /loans — creates the loan, returns loanId {@link #approveLoan} —
 * POST /loans/{loanId}?command=approve — approves the loan {@link #disburseLoan} — POST
 * /loans/{loanId}?command=disburse — disburses funds
 */
public interface FineractLoanApiClient {

  FineractLoanProductResponse getLoanProductById(Long productId);

  FineractClientDetailsResponse getClientById(Long clientId);

  FineractLoanProductTemplateResponse getLoanProductTemplate();

  FineractLoanApplicationTemplateResponse getLoanApplicationTemplate(Long clientId, Long productId);

  FineractLoanDetailsResponse getLoan(Long loanId);

  Optional<FineractLoanDetailsResponse> getLoanByExternalReference(String externalReference);

  List<FineractLoanTransactionResponse> getLoanTransactions(Long loanId);

  Optional<FineractLoanTransactionResponse> getLoanTransactionByExternalId(
      Long loanId, String externalTransactionId);

  /**
   * Creates a loan in Fineract for an approved LOS application.
   *
   * @param request the loan creation payload
   * @return the Fineract response identifying the created loan
   */
  FineractLoanCreateResponse createLoan(FineractLoanCreateRequest request);

  /**
   * Approves a Fineract loan that was previously created.
   *
   * @param loanId the Fineract loan identifier
   * @param request the approval payload containing approval date and optional parameters
   * @return the Fineract response confirming approval
   */
  FineractLoanResponse approveLoan(Long loanId, FineractLoanRequest request);

  /**
   * Disburses a Fineract loan that was previously approved.
   *
   * @param loanId the Fineract loan identifier
   * @param request the disbursement payload containing disbursement date and optional parameters
   * @return the Fineract response confirming disbursement
   */
  FineractLoanResponse disburseLoan(Long loanId, FineractLoanRequest request);
}
