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

package org.apache.fineract.los.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.fineract.los.bridge.dto.FineractLoanCreateRequest;
import org.apache.fineract.los.bridge.dto.FineractLoanRequest;
import org.apache.fineract.los.config.CorrelationIdFilter;
import org.apache.fineract.los.exception.FineractErrorClassification;
import org.apache.fineract.los.exception.FineractIntegrationException;
import org.apache.fineract.los.exception.FineractRetrySafety;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.MDC;

/** Offline HTTP contract tests using an ephemeral loopback server. */
class RestFineractLoanApiClientTest {

  private final ObjectMapper objectMapper = new ObjectMapper();

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  @Test
  void normalizesOriginAndCanonicalApiBaseAndRejectsConflictingPaths() {
    assertThat(FineractApiBaseUrl.normalize("https://fineract.example/"))
        .isEqualTo("https://fineract.example/fineract-provider/api/v1");
    assertThat(FineractApiBaseUrl.normalize("https://fineract.example/fineract-provider/api/v1/"))
        .isEqualTo("https://fineract.example/fineract-provider/api/v1");
    assertThatThrownBy(() -> FineractApiBaseUrl.normalize("https://fineract.example/api/v1"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                FineractApiBaseUrl.normalize(
                    "https://fineract.example/fineract-provider/api/v1/fineract-provider/api/v1"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FineractApiBaseUrl.normalize("https://user:pass@fineract.example"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void sendsConfiguredAuthenticationTenantAndCorrelationHeadersAndParsesProduct() throws Exception {
    final String body =
        "{\"id\":17,\"currency\":{\"code\":\"USD\",\"decimalPlaces\":2},"
            + "\"minPrincipal\":100,\"maxPrincipal\":5000,\"repaymentEvery\":1,"
            + "\"interestRatePerPeriod\":2.5,\"amortizationType\":{\"id\":1},"
            + "\"interestType\":{\"id\":0},\"interestCalculationPeriodType\":{\"id\":1},"
            + "\"transactionProcessingStrategyCode\":\"strategy-a\",\"addedInFuture\":true}";
    try (LocalServer server = new LocalServer(200, body, 0)) {
      final FineractClientProperties properties = properties(server.url());
      properties.setTenantHeaderName("X-Test-Tenant");
      MDC.put(CorrelationIdFilter.MDC_KEY, "corr-stage2-1");
      final RestFineractLoanApiClient client = client(properties);

      final var product = client.getLoanProductById(17L);

      assertThat(product.getId()).isEqualTo(17L);
      assertThat(product.getCurrency().getCode()).isEqualTo("USD");
      assertThat(product.getMinPrincipal()).isEqualByComparingTo("100");
      assertThat(server.path.get()).isEqualTo("/fineract-provider/api/v1/loanproducts/17");
      assertThat(server.authorization.get()).isEqualTo("Basic c3ZjLXNlcnZpY2U6c2VjcmV0");
      assertThat(server.tenant.get()).isEqualTo("tenant-z");
      assertThat(server.correlation.get()).isEqualTo("corr-stage2-1");
      assertThat(server.accept.get()).contains("application/json");
    }
  }

  @Test
  void readsProductAndClientProductTemplatesWithTypedOptionalFields() throws Exception {
    try (LocalServer server =
        new LocalServer(
            200,
            "{\"amortizationTypeOptions\":[{\"id\":1,\"code\":\"equal\"}],"
                + "\"addedInFuture\":{}}",
            0)) {
      final RestFineractLoanApiClient client = client(properties(server.url()));
      assertThat(client.getLoanProductTemplate().getAmortizationTypeOptions())
          .singleElement()
          .extracting(option -> option.getId())
          .isEqualTo(1L);
      assertThat(server.path.get()).isEqualTo("/fineract-provider/api/v1/loanproducts/template");
    }

    try (LocalServer server =
        new LocalServer(
            200,
            "{\"clientId\":4,\"productId\":17,\"principal\":750,"
                + "\"repaymentEvery\":2,\"interestRatePerPeriod\":3.25,"
                + "\"currency\":{\"code\":\"EUR\"},\"productOptions\":[{\"id\":17}]}",
            0)) {
      final var template = client(properties(server.url())).getLoanApplicationTemplate(4L, 17L);
      assertThat(template.getClientId()).isEqualTo(4L);
      assertThat(template.getProductId()).isEqualTo(17L);
      assertThat(template.getPrincipal()).isEqualByComparingTo("750");
      assertThat(template.getCurrency().getCode()).isEqualTo("EUR");
      assertThat(server.path.get())
          .isEqualTo(
              "/fineract-provider/api/v1/loans/template?templateType=individual&clientId=4&productId=17");
    }
  }

  @Test
  void readsConfiguredClientIdentityThroughRestAdapter() {
    try (LocalServer server =
        new LocalServer(200, "{\"id\":44,\"displayName\":\"Test client\",\"active\":true}", 0)) {
      final var response = client(properties(server.url())).getClientById(44L);
      assertThat(response.getId()).isEqualTo(44L);
      assertThat(response.getDisplayName()).isEqualTo("Test client");
      assertThat(response.getActive()).isTrue();
      assertThat(server.path.get()).isEqualTo("/fineract-provider/api/v1/clients/44");
    }
  }

  @Test
  void financialPostRedirectIsNotFollowedAndRequiresReconciliation() {
    try (LocalServer target = new LocalServer(200, "{\"loanId\":88}", 0);
        LocalServer origin = new LocalServer(302, "", 0, target.url() + "/redirected")) {
      final RestFineractLoanApiClient client = client(properties(origin.url()));

      assertThatThrownBy(
              () ->
                  client.disburseLoan(
                      88L,
                      FineractLoanRequest.builder()
                          .actualDisbursementDate("03 December 2026")
                          .transactionAmount(new java.math.BigDecimal("750.00"))
                          .externalId("LOS-DISB-operation-redirect")
                          .build()))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure ->
                  assertThat(((FineractIntegrationException) failure).getRetrySafety())
                      .isEqualTo(FineractRetrySafety.RECONCILE_BEFORE_RETRY));

      assertThat(origin.requestCount.get()).isEqualTo(1);
      assertThat(target.requestCount.get()).isZero();
    }
  }

  @Test
  void retrievesLoanByIdAndExternalReferenceAndParsesDisbursementTransaction() throws Exception {
    final String loanJson =
        "{\"id\":99,\"externalId\":\"LOS-ref-99\",\"clientId\":4,\"loanProductId\":17,"
            + "\"principal\":750,\"status\":{\"code\":\"loanStatusType.active\",\"value\":\"Active\"},"
            + "\"timeline\":{\"actualDisbursementDate\":[2026,11,3]},"
            + "\"transactions\":[{\"id\":801,\"amount\":750,\"date\":[2026,11,3],"
            + "\"type\":{\"disbursement\":true}}]}";
    try (LocalServer server = new LocalServer(200, loanJson, 0)) {
      final RestFineractLoanApiClient client = client(properties(server.url()));
      assertThat(client.getLoan(99L).getStatus().getCode()).isEqualTo("loanStatusType.active");
      assertThat(server.path.get()).isEqualTo("/fineract-provider/api/v1/loans/99");
      final var transactions = client.getLoanTransactions(99L);
      assertThat(server.path.get())
          .isEqualTo("/fineract-provider/api/v1/loans/99?associations=transactions");
      assertThat(transactions).hasSize(1);
      assertThat(transactions.getFirst().getId()).isEqualTo(801L);
      assertThat(transactions.getFirst().getType().getDisbursement()).isTrue();
    }

    try (LocalServer server = new LocalServer(200, loanJson, 0)) {
      assertThat(
              client(properties(server.url()))
                  .getLoanByExternalReference("LOS-ref-99")
                  .orElseThrow()
                  .getId())
          .isEqualTo(99L);
      assertThat(server.path.get())
          .isEqualTo("/fineract-provider/api/v1/loans/external-id/LOS-ref-99");
    }
  }

  @Test
  void externalReferenceLookupReturnsEmptyOnlyForNotFound() {
    try (LocalServer server = new LocalServer(404, "{\"error\":\"not found\"}", 0)) {
      assertThat(client(properties(server.url())).getLoanByExternalReference("LOS-absent"))
          .isEmpty();
    }
  }

  @Test
  void transactionExternalIdLookupEncodesPathSegmentAndMapsVerifiedResponse() {
    final String transactionJson =
        "{\"id\":91,\"type\":{\"disbursement\":true},\"date\":[2026,12,3],"
            + "\"amount\":750.00,\"netDisbursalAmount\":750.00,"
            + "\"externalId\":\"LOS-DISB-ref / 1\",\"manuallyReversed\":false,"
            + "\"reversalExternalId\":null,\"reversedOnDate\":null}";
    try (LocalServer server = new LocalServer(200, transactionJson, 0)) {
      final var transaction =
          client(properties(server.url()))
              .getLoanTransactionByExternalId(88L, "LOS-DISB-ref / 1")
              .orElseThrow();
      assertThat(server.path.get())
          .isEqualTo(
              "/fineract-provider/api/v1/loans/88/transactions/external-id/LOS-DISB-ref%20%2F%201");
      assertThat(transaction.getId()).isEqualTo(91L);
      assertThat(transaction.getExternalId()).isEqualTo("LOS-DISB-ref / 1");
      assertThat(transaction.getNetDisbursalAmount()).isEqualByComparingTo("750.00");
      assertThat(transaction.getManuallyReversed()).isFalse();
      assertThat(transaction.getReversalExternalId()).isNull();
      assertThat(transaction.getReversedOnDate()).isNull();
    }
  }

  @Test
  void transactionExternalIdLookupReturnsEmptyOnlyForNotFound() {
    try (LocalServer server = new LocalServer(404, "{\"error\":\"not found\"}", 0)) {
      assertThat(client(properties(server.url())).getLoanTransactionByExternalId(88L, "LOS-DISB-x"))
          .isEmpty();
    }
  }

  @Test
  void transactionExternalIdLookupClassifiesAuthenticationFailure() {
    try (LocalServer server = new LocalServer(401, "{\"code\":\"auth.failed\"}", 0)) {
      assertThatThrownBy(
              () ->
                  client(properties(server.url()))
                      .getLoanTransactionByExternalId(88L, "LOS-DISB-operation-1"))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure -> {
                final FineractIntegrationException integration =
                    (FineractIntegrationException) failure;
                assertThat(integration.getOperation())
                    .isEqualTo(
                        FineractIntegrationException.Operation.GET_LOAN_TRANSACTION_BY_EXTERNAL_ID);
                assertThat(integration.getUpstreamStatus()).isEqualTo(401);
                assertThat(integration.getClassification())
                    .isEqualTo(FineractErrorClassification.AUTHENTICATION);
              });
    }
  }

  @Test
  void transactionExternalIdLookupUsesConfiguredTimeout() {
    try (LocalServer server = new LocalServer(200, "{\"id\":91}", 500)) {
      final FineractClientProperties properties = properties(server.url());
      properties.setReadTimeoutMs(75);
      assertThatThrownBy(
              () -> client(properties).getLoanTransactionByExternalId(88L, "LOS-DISB-operation-1"))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure ->
                  assertThat(((FineractIntegrationException) failure).getClassification())
                      .isEqualTo(FineractErrorClassification.TIMEOUT));
    }
  }

  @Test
  void createUsesJsonContractAndRejectsMissingLoanId() throws Exception {
    try (LocalServer server = new LocalServer(200, "{\"loanId\":321,\"resourceId\":321}", 0)) {
      final FineractLoanCreateRequest request =
          FineractLoanCreateRequest.builder()
              .clientId(4L)
              .productId(17L)
              .principal(new java.math.BigDecimal("750.00"))
              .build();
      final var response = client(properties(server.url())).createLoan(request);
      assertThat(response.getLoanId()).isEqualTo(321L);
      assertThat(server.path.get()).isEqualTo("/fineract-provider/api/v1/loans");
      assertThat(server.contentType.get()).contains("application/json");
      final JsonNode sent = objectMapper.readTree(server.requestBody.get());
      assertThat(sent.path("clientId").asLong()).isEqualTo(4L);
      assertThat(sent.path("productId").asLong()).isEqualTo(17L);
      assertThat(sent.path("principal").decimalValue()).isEqualByComparingTo("750.00");
    }

    try (LocalServer server = new LocalServer(200, "{\"resourceId\":321}", 0)) {
      assertThatThrownBy(
              () ->
                  client(properties(server.url()))
                      .createLoan(
                          FineractLoanCreateRequest.builder().clientId(4L).productId(17L).build()))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure ->
                  assertThat(((FineractIntegrationException) failure).getClassification())
                      .isEqualTo(FineractErrorClassification.INVALID_RESPONSE));
    }
  }

  @Test
  void approvalAndDisbursementCommandsUseDocumentedPathsAndTypedResponses() throws Exception {
    final FineractLoanRequest approval =
        FineractLoanRequest.builder()
            .approvedOnDate("03 December 2026")
            .locale("en")
            .dateFormat("dd MMMM yyyy")
            .build();
    try (LocalServer server = new LocalServer(200, "{\"loanId\":88,\"resourceId\":88}", 0)) {
      assertThat(client(properties(server.url())).approveLoan(88L, approval).getLoanId())
          .isEqualTo(88L);
      assertThat(server.path.get()).isEqualTo("/fineract-provider/api/v1/loans/88?command=approve");
      final JsonNode sent = objectMapper.readTree(server.requestBody.get());
      assertThat(sent.path("approvedOnDate").asText()).isEqualTo("03 December 2026");
    }

    final FineractLoanRequest disbursement =
        FineractLoanRequest.builder()
            .actualDisbursementDate("03 December 2026")
            .transactionAmount(new java.math.BigDecimal("750.00"))
            .externalId("LOS-DISB-operation-1")
            .locale("en")
            .dateFormat("dd MMMM yyyy")
            .build();
    try (LocalServer server = new LocalServer(200, "{\"loanId\":88,\"resourceId\":88}", 0)) {
      assertThat(client(properties(server.url())).disburseLoan(88L, disbursement).getResourceId())
          .isEqualTo(88L);
      assertThat(server.path.get())
          .isEqualTo("/fineract-provider/api/v1/loans/88?command=disburse");
      assertThat(
              objectMapper
                  .readTree(server.requestBody.get())
                  .path("transactionAmount")
                  .decimalValue())
          .isEqualByComparingTo("750.00");
      assertThat(objectMapper.readTree(server.requestBody.get()).path("externalId").asText())
          .isEqualTo("LOS-DISB-operation-1");
    }
  }

  @ParameterizedTest
  @CsvSource({
    "400, VALIDATION",
    "401, AUTHENTICATION",
    "403, UNEXPECTED_RESPONSE",
    "404, NOT_FOUND",
    "409, CONFLICT",
    "429, RATE_LIMITED",
    "503, SERVER_ERROR"
  })
  void classifiesHttpErrorsWithoutRetainingRawMessages(final int status, final String expected) {
    final String body =
        "{\"userMessageGlobalisationCode\":\"loan.error.test\","
            + "\"defaultUserMessage\":\"sensitive applicant detail secret-123\"}";
    try (LocalServer server = new LocalServer(status, body, 0)) {
      assertThatThrownBy(() -> client(properties(server.url())).getLoanProductById(17L))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure -> {
                final FineractIntegrationException integration =
                    (FineractIntegrationException) failure;
                assertThat(integration.getUpstreamStatus()).isEqualTo(status);
                assertThat(integration.getClassification().name()).isEqualTo(expected);
                assertThat(integration.getUpstreamErrorCode()).isEqualTo("loan.error.test");
                assertThat(integration.getMessage()).doesNotContain("sensitive", "secret-123");
              });
    }
  }

  @ParameterizedTest
  @CsvSource({
    "403,error.msg.loan.duplicate.externalId,CREATE_LOAN,DUPLICATE_EXTERNAL_ID",
    "403,error.msg.not.authorized,APPROVE_LOAN,AUTHORIZATION",
    "400,error.msg.loan.disbursal.account.is.not.approve.not.disbursed.state,DISBURSE_LOAN,INVALID_STATE",
    "403,error.msg.actual.disbursement.date.does.not.match.with.expected.disbursal.date,DISBURSE_LOAN,DOMAIN_RULE",
    "401,error.msg.not.authenticated,CREATE_LOAN,AUTHENTICATION",
    "400,validation.msg.loan.transaction.externalId.value.must.be.unique,DISBURSE_LOAN,DUPLICATE_EXTERNAL_ID",
    "401,error.msg.invalid.tenant.identifier,CREATE_LOAN,AUTHENTICATION",
    "403,error.msg.loan.disbursal.cannot.be.before.approval.date,DISBURSE_LOAN,INVALID_STATE",
    "403,error.msg.loan.application.disbursement.date.on.non.working.day,DISBURSE_LOAN,DOMAIN_RULE",
    "403,error.msg.loan.application.disbursement.date.on.holiday,DISBURSE_LOAN,DOMAIN_RULE",
    "403,error.msg.loan.application.disbursement.date.do.not.match.meeting.date,DISBURSE_LOAN,DOMAIN_RULE",
    "403,error.msg.loan.actualdisbursementdate.before.submittedDate,DISBURSE_LOAN,DOMAIN_RULE",
    "400,error.msg.unmapped,DISBURSE_LOAN,VALIDATION",
    "403,error.msg.unmapped,CREATE_LOAN,UNEXPECTED_RESPONSE"
  })
  void classifiesStructuredFinancialErrorsAndRequiresReconciliation(
      final int status,
      final String errorCode,
      final String operationName,
      final String expectedClassification) {
    final FineractIntegrationException.Operation operation =
        FineractIntegrationException.Operation.valueOf(operationName);
    final String body = "{\"userMessageGlobalisationCode\":\"" + errorCode + "\"}";
    try (LocalServer server = new LocalServer(status, body, 0)) {
      assertThatThrownBy(
              () -> invokeFinancialOperation(client(properties(server.url())), operation))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure -> {
                final FineractIntegrationException integration =
                    (FineractIntegrationException) failure;
                assertThat(integration.getClassification().name())
                    .isEqualTo(expectedClassification);
                assertThat(integration.getUpstreamStatus()).isEqualTo(status);
                assertThat(integration.getUpstreamErrorCode()).isEqualTo(errorCode);
                assertThat(integration.getRetrySafety())
                    .isEqualTo(FineractRetrySafety.RECONCILE_BEFORE_RETRY);
              });
      assertThat(server.requestCount.get()).isEqualTo(1);
    }
  }

  @Test
  void specificNestedCodeTakesPrecedenceOverGenericRootAndIsRetainedWithRoot() {
    final String rootCode = "validation.msg.validation.errors.exist";
    final String nestedCode = "validation.msg.loan.transaction.externalId.value.must.be.unique";
    final String body =
        "{\"userMessageGlobalisationCode\":\""
            + rootCode
            + "\",\"errors\":[{\"userMessageGlobalisationCode\":\""
            + nestedCode
            + "\"}]}";
    try (LocalServer server = new LocalServer(400, body, 0)) {
      assertThatThrownBy(
              () ->
                  client(properties(server.url()))
                      .disburseLoan(88L, FineractLoanRequest.builder().build()))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure -> {
                final FineractIntegrationException integration =
                    (FineractIntegrationException) failure;
                assertThat(integration.getClassification())
                    .isEqualTo(FineractErrorClassification.DUPLICATE_EXTERNAL_ID);
                assertThat(integration.getUpstreamRootErrorCode()).isEqualTo(rootCode);
                assertThat(integration.getUpstreamErrorCode()).isEqualTo(nestedCode);
              });
    }
  }

  @Test
  void multipleNestedCodesAreClassifiedDeterministically() {
    final String rootCode = "validation.msg.domain.rule.violation";
    final String stateCode = "error.msg.loan.disbursal.cannot.be.before.approval.date";
    final String dateCode =
        "error.msg.actual.disbursement.date.does.not.match.with.expected.disbursal.date";
    for (final String errors :
        new String[] {
          "[{\"userMessageGlobalisationCode\":\""
              + dateCode
              + "\"},{\"userMessageGlobalisationCode\":\""
              + stateCode
              + "\"}]",
          "[{\"userMessageGlobalisationCode\":\""
              + stateCode
              + "\"},{\"userMessageGlobalisationCode\":\""
              + dateCode
              + "\"}]"
        }) {
      final String body =
          "{\"userMessageGlobalisationCode\":\"" + rootCode + "\",\"errors\":" + errors + "}";
      try (LocalServer server = new LocalServer(403, body, 0)) {
        assertThatThrownBy(
                () ->
                    client(properties(server.url()))
                        .disburseLoan(88L, FineractLoanRequest.builder().build()))
            .isInstanceOf(FineractIntegrationException.class)
            .satisfies(
                failure -> {
                  final FineractIntegrationException integration =
                      (FineractIntegrationException) failure;
                  assertThat(integration.getClassification())
                      .isEqualTo(FineractErrorClassification.INVALID_STATE);
                  assertThat(integration.getUpstreamErrorCode()).isEqualTo(stateCode);
                  assertThat(integration.getUpstreamRootErrorCode()).isEqualTo(rootCode);
                });
      }
    }
  }

  @Test
  void malformedAndMissingStructuredCodesRemainConservative() {
    for (final String body : new String[] {"{", "{\"defaultUserMessage\":\"sensitive detail\"}"}) {
      try (LocalServer server = new LocalServer(403, body, 0)) {
        assertThatThrownBy(
                () ->
                    client(properties(server.url()))
                        .createLoan(
                            FineractLoanCreateRequest.builder()
                                .clientId(4L)
                                .productId(17L)
                                .build()))
            .isInstanceOf(FineractIntegrationException.class)
            .satisfies(
                failure -> {
                  final FineractIntegrationException integration =
                      (FineractIntegrationException) failure;
                  assertThat(integration.getClassification())
                      .isEqualTo(FineractErrorClassification.UNEXPECTED_RESPONSE);
                  assertThat(integration.getUpstreamErrorCode()).isNull();
                  assertThat(integration.getRetrySafety())
                      .isEqualTo(FineractRetrySafety.RECONCILE_BEFORE_RETRY);
                  assertThat(integration.getMessage()).doesNotContain("sensitive detail");
                });
      }
    }
  }

  @Test
  void financialPostServerFailureRequiresReconciliationBeforeRetry() {
    try (LocalServer server = new LocalServer(503, "{\"code\":\"server.down\"}", 0)) {
      assertThatThrownBy(
              () ->
                  client(properties(server.url()))
                      .createLoan(
                          FineractLoanCreateRequest.builder().clientId(4L).productId(17L).build()))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure ->
                  assertThat(((FineractIntegrationException) failure).getRetrySafety())
                      .isEqualTo(FineractRetrySafety.RECONCILE_BEFORE_RETRY));
      assertThat(server.requestCount.get()).isEqualTo(1);
    }
  }

  @Test
  void malformedAndEmptyJsonAreClassifiedAsInvalidResponses() {
    for (final String body : new String[] {"{", ""}) {
      try (LocalServer server = new LocalServer(200, body, 0)) {
        assertThatThrownBy(() -> client(properties(server.url())).getLoanProductById(17L))
            .isInstanceOf(FineractIntegrationException.class)
            .satisfies(
                failure ->
                    assertThat(((FineractIntegrationException) failure).getClassification())
                        .isEqualTo(FineractErrorClassification.INVALID_RESPONSE));
      }
    }
  }

  @Test
  void responseTimeoutUsesConfiguredReadTimeout() {
    try (LocalServer server = new LocalServer(200, "{\"id\":17}", 500)) {
      final FineractClientProperties properties = properties(server.url());
      properties.setReadTimeoutMs(75);
      assertThatThrownBy(() -> client(properties).getLoanProductById(17L))
          .isInstanceOf(FineractIntegrationException.class)
          .satisfies(
              failure ->
                  assertThat(((FineractIntegrationException) failure).getClassification())
                      .isEqualTo(FineractErrorClassification.TIMEOUT));
    }
  }

  @Test
  void connectionFailureIsClassifiedAndReadRetryIsSafe() throws Exception {
    final int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    final FineractClientProperties properties = properties("http://127.0.0.1:" + port);
    assertThatThrownBy(() -> client(properties).getLoanProductById(17L))
        .isInstanceOf(FineractIntegrationException.class)
        .satisfies(
            failure -> {
              final FineractIntegrationException integration =
                  (FineractIntegrationException) failure;
              assertThat(integration.getClassification())
                  .isEqualTo(FineractErrorClassification.CONNECTION_FAILURE);
              assertThat(integration.getRetrySafety()).isEqualTo(FineractRetrySafety.SAFE_TO_RETRY);
            });
  }

  private RestFineractLoanApiClient client(final FineractClientProperties properties) {
    return new RestFineractLoanApiClient(
        properties, objectMapper, RestFineractLoanApiClient.createRequestFactory(properties));
  }

  private static void invokeFinancialOperation(
      final RestFineractLoanApiClient client,
      final FineractIntegrationException.Operation operation) {
    switch (operation) {
      case CREATE_LOAN ->
          client.createLoan(
              FineractLoanCreateRequest.builder().clientId(4L).productId(17L).build());
      case APPROVE_LOAN ->
          client.approveLoan(
              88L, FineractLoanRequest.builder().approvedOnDate("03 December 2026").build());
      case DISBURSE_LOAN ->
          client.disburseLoan(
              88L,
              FineractLoanRequest.builder()
                  .actualDisbursementDate("03 December 2026")
                  .transactionAmount(new java.math.BigDecimal("750.00"))
                  .externalId("LOS-DISB-operation-1")
                  .build());
      default -> throw new IllegalArgumentException("Operation is not a financial POST");
    }
  }

  private static FineractClientProperties properties(final String baseUrl) {
    final FineractClientProperties properties = new FineractClientProperties();
    properties.setBaseUrl(baseUrl);
    properties.setTenantId("tenant-z");
    properties.setTenantHeaderName("Fineract-Platform-TenantId");
    properties.setUsername("svc-service");
    properties.setPassword("secret");
    properties.setConnectTimeoutMs(500);
    properties.setReadTimeoutMs(1000);
    return properties;
  }

  private static final class LocalServer implements AutoCloseable {

    private final HttpServer server;
    private final String redirectLocation;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> tenant = new AtomicReference<>();
    private final AtomicReference<String> correlation = new AtomicReference<>();
    private final AtomicReference<String> accept = new AtomicReference<>();
    private final AtomicReference<String> contentType = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>("");
    private final AtomicInteger requestCount = new AtomicInteger();

    private LocalServer(final int status, final String body, final long delayMs) {
      this(status, body, delayMs, null);
    }

    private LocalServer(
        final int status, final String body, final long delayMs, final String redirectLocation) {
      this.redirectLocation = redirectLocation;
      try {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      } catch (IOException exception) {
        throw new IllegalStateException(exception);
      }
      server.createContext(
          "/",
          exchange -> {
            capture(exchange);
            if (delayMs > 0) {
              try {
                Thread.sleep(delayMs);
              } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
              }
            }
            if (redirectLocation != null) {
              exchange.getResponseHeaders().add("Location", redirectLocation);
            }
            respond(exchange, status, body);
          });
      server.start();
    }

    private String url() {
      return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void capture(final HttpExchange exchange) throws IOException {
      requestCount.incrementAndGet();
      path.set(exchange.getRequestURI().toString());
      authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
      tenant.set(exchange.getRequestHeaders().getFirst("X-Test-Tenant"));
      correlation.set(exchange.getRequestHeaders().getFirst("X-Correlation-Id"));
      accept.set(exchange.getRequestHeaders().getFirst("Accept"));
      contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
      requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static void respond(final HttpExchange exchange, final int status, final String body)
        throws IOException {
      final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      if (body.isEmpty()) {
        exchange.sendResponseHeaders(status, -1);
      } else {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.getResponseHeaders().add("X-Correlation-Id", "upstream-corr-9");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
      }
      exchange.close();
    }

    @Override
    public void close() {
      server.stop(0);
    }
  }
}
