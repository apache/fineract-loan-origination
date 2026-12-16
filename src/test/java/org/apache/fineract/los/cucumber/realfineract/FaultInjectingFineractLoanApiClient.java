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

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.apache.fineract.los.bridge.FineractLoanApiClient;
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

/**
 * Test-only adapter decorator that drops one successful financial response to exercise recovery.
 */
final class FaultInjectingFineractLoanApiClient implements FineractLoanApiClient {

  private final FineractLoanApiClient delegate;
  private final AtomicReference<FineractIntegrationException.Operation> loseResponseAfter =
      new AtomicReference<>();
  private final AtomicInteger createPosts = new AtomicInteger();
  private final AtomicInteger approvalPosts = new AtomicInteger();
  private final AtomicInteger disbursementPosts = new AtomicInteger();

  FaultInjectingFineractLoanApiClient(final FineractLoanApiClient delegate) {
    this.delegate = delegate;
  }

  void resetAndArm(final String step) {
    createPosts.set(0);
    approvalPosts.set(0);
    disbursementPosts.set(0);
    loseResponseAfter.set(
        switch (step) {
          case "create" -> FineractIntegrationException.Operation.CREATE_LOAN;
          case "approve" -> FineractIntegrationException.Operation.APPROVE_LOAN;
          case "disburse" -> FineractIntegrationException.Operation.DISBURSE_LOAN;
          default -> throw new IllegalArgumentException("Unsupported response-loss step");
        });
  }

  int createPostCount() {
    return createPosts.get();
  }

  int approvalPostCount() {
    return approvalPosts.get();
  }

  int disbursementPostCount() {
    return disbursementPosts.get();
  }

  @Override
  public FineractLoanProductResponse getLoanProductById(final Long productId) {
    return delegate.getLoanProductById(productId);
  }

  @Override
  public FineractClientDetailsResponse getClientById(final Long clientId) {
    return delegate.getClientById(clientId);
  }

  @Override
  public FineractLoanProductTemplateResponse getLoanProductTemplate() {
    return delegate.getLoanProductTemplate();
  }

  @Override
  public FineractLoanApplicationTemplateResponse getLoanApplicationTemplate(
      final Long clientId, final Long productId) {
    return delegate.getLoanApplicationTemplate(clientId, productId);
  }

  @Override
  public FineractLoanDetailsResponse getLoan(final Long loanId) {
    return delegate.getLoan(loanId);
  }

  @Override
  public Optional<FineractLoanDetailsResponse> getLoanByExternalReference(
      final String externalReference) {
    return delegate.getLoanByExternalReference(externalReference);
  }

  @Override
  public List<FineractLoanTransactionResponse> getLoanTransactions(final Long loanId) {
    return delegate.getLoanTransactions(loanId);
  }

  @Override
  public Optional<FineractLoanTransactionResponse> getLoanTransactionByExternalId(
      final Long loanId, final String externalTransactionId) {
    return delegate.getLoanTransactionByExternalId(loanId, externalTransactionId);
  }

  @Override
  public FineractLoanCreateResponse createLoan(final FineractLoanCreateRequest request) {
    createPosts.incrementAndGet();
    return afterSuccessfulPost(
        FineractIntegrationException.Operation.CREATE_LOAN, () -> delegate.createLoan(request));
  }

  @Override
  public FineractLoanResponse approveLoan(final Long loanId, final FineractLoanRequest request) {
    approvalPosts.incrementAndGet();
    return afterSuccessfulPost(
        FineractIntegrationException.Operation.APPROVE_LOAN,
        () -> delegate.approveLoan(loanId, request));
  }

  @Override
  public FineractLoanResponse disburseLoan(final Long loanId, final FineractLoanRequest request) {
    disbursementPosts.incrementAndGet();
    return afterSuccessfulPost(
        FineractIntegrationException.Operation.DISBURSE_LOAN,
        () -> delegate.disburseLoan(loanId, request));
  }

  private <T> T afterSuccessfulPost(
      final FineractIntegrationException.Operation operation, final Supplier<T> post) {
    final T response = post.get();
    if (loseResponseAfter.compareAndSet(operation, null)) {
      throw new FineractIntegrationException(
          operation,
          null,
          FineractErrorClassification.TIMEOUT,
          null,
          null,
          FineractRetrySafety.RECONCILE_BEFORE_RETRY,
          new IOException("Integration test suppressed a completed response"));
    }
    return response;
  }
}
