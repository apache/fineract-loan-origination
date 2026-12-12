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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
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
import org.apache.fineract.los.config.CorrelationIdFilter;
import org.apache.fineract.los.exception.FineractErrorClassification;
import org.apache.fineract.los.exception.FineractIntegrationException;
import org.apache.fineract.los.exception.FineractRetrySafety;
import org.apache.fineract.los.exception.FineractStructuredErrorClassifier;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** REST adapter for Fineract's public loan, product, template, and transaction read APIs. */
@Slf4j
@Component
@ConditionalOnProperty(
    prefix = "los.fineract",
    name = "mock-enabled",
    havingValue = "false",
    matchIfMissing = true)
public class RestFineractLoanApiClient implements FineractLoanApiClient {

  private static final String CORRELATION_HEADER = "X-Correlation-Id";
  private static final String CORRELATION_PATTERN = "[A-Za-z0-9._:-]{1,100}";

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  @Autowired
  public RestFineractLoanApiClient(final FineractClientProperties properties) {
    this(properties, new ObjectMapper(), createRequestFactory(properties));
  }

  RestFineractLoanApiClient(
      final FineractClientProperties properties,
      final ObjectMapper objectMapper,
      final ClientHttpRequestFactory requestFactory) {
    this.objectMapper = objectMapper;
    this.restClient =
        RestClient.builder()
            .baseUrl(FineractApiBaseUrl.normalize(properties.getBaseUrl()))
            .requestFactory(requestFactory)
            .defaultHeader(HttpHeaders.AUTHORIZATION, basicAuthHeader(properties))
            .defaultHeader(properties.getTenantHeaderName(), properties.getTenantId())
            .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
            .requestInterceptor(
                (request, body, execution) -> {
                  final String correlationId =
                      safeCorrelationId(MDC.get(CorrelationIdFilter.MDC_KEY));
                  if (correlationId != null) {
                    request.getHeaders().set(CORRELATION_HEADER, correlationId);
                  }
                  return execution.execute(request, body);
                })
            .build();
  }

  /** Uses the JVM trust store and hostname verification; no trust-all TLS path is provided. */
  static HttpComponentsClientHttpRequestFactory createRequestFactory(
      final FineractClientProperties properties) {
    if (properties.getConnectTimeoutMs() <= 0 || properties.getReadTimeoutMs() <= 0) {
      throw new IllegalArgumentException("Fineract HTTP timeouts must be positive");
    }
    final RequestConfig requestConfig =
        RequestConfig.custom()
            .setConnectionRequestTimeout(Timeout.ofMilliseconds(properties.getConnectTimeoutMs()))
            .setResponseTimeout(Timeout.ofMilliseconds(properties.getReadTimeoutMs()))
            .build();
    final ConnectionConfig connectionConfig =
        ConnectionConfig.custom()
            .setConnectTimeout(Timeout.ofMilliseconds(properties.getConnectTimeoutMs()))
            .build();
    final var connectionManager =
        PoolingHttpClientConnectionManagerBuilder.create()
            .setDefaultConnectionConfig(connectionConfig)
            .build();
    final CloseableHttpClient httpClient =
        HttpClients.custom()
            .setConnectionManager(connectionManager)
            .setDefaultRequestConfig(requestConfig)
            .disableAutomaticRetries()
            .disableRedirectHandling()
            .build();
    final HttpComponentsClientHttpRequestFactory requestFactory =
        new HttpComponentsClientHttpRequestFactory(httpClient);
    requestFactory.setConnectionRequestTimeout(properties.getConnectTimeoutMs());
    requestFactory.setReadTimeout(properties.getReadTimeoutMs());
    return requestFactory;
  }

  @Override
  public FineractLoanProductResponse getLoanProductById(final Long productId) {
    requirePositiveId(productId, "productId");
    final FineractLoanProductResponse product =
        execute(
            FineractIntegrationException.Operation.GET_LOAN_PRODUCT,
            () ->
                restClient
                    .get()
                    .uri("/loanproducts/{productId}", productId)
                    .retrieve()
                    .body(FineractLoanProductResponse.class));
    if (product.getId() == null || !productId.equals(product.getId())) {
      throw invalidResponse(FineractIntegrationException.Operation.GET_LOAN_PRODUCT, null);
    }
    return product;
  }

  @Override
  public FineractLoanProductTemplateResponse getLoanProductTemplate() {
    return execute(
        FineractIntegrationException.Operation.GET_LOAN_PRODUCT_TEMPLATE,
        () ->
            restClient
                .get()
                .uri("/loanproducts/template")
                .retrieve()
                .body(FineractLoanProductTemplateResponse.class));
  }

  @Override
  public FineractClientDetailsResponse getClientById(final Long clientId) {
    requirePositiveId(clientId, "clientId");
    final FineractClientDetailsResponse client =
        execute(
            FineractIntegrationException.Operation.GET_CLIENT,
            () ->
                restClient
                    .get()
                    .uri("/clients/{clientId}", clientId)
                    .retrieve()
                    .body(FineractClientDetailsResponse.class));
    if (client.getId() == null || !clientId.equals(client.getId())) {
      throw invalidResponse(FineractIntegrationException.Operation.GET_CLIENT, null);
    }
    return client;
  }

  @Override
  public FineractLoanApplicationTemplateResponse getLoanApplicationTemplate(
      final Long clientId, final Long productId) {
    requirePositiveId(clientId, "clientId");
    requirePositiveId(productId, "productId");
    final FineractLoanApplicationTemplateResponse template =
        execute(
            FineractIntegrationException.Operation.GET_LOAN_APPLICATION_TEMPLATE,
            () ->
                restClient
                    .get()
                    .uri(
                        uriBuilder ->
                            uriBuilder
                                .path("/loans/template")
                                .queryParam("templateType", "individual")
                                .queryParam("clientId", clientId)
                                .queryParam("productId", productId)
                                .build())
                    .retrieve()
                    .body(FineractLoanApplicationTemplateResponse.class));
    if ((template.getClientId() != null && !clientId.equals(template.getClientId()))
        || (template.getProductId() != null && !productId.equals(template.getProductId()))) {
      throw invalidResponse(
          FineractIntegrationException.Operation.GET_LOAN_APPLICATION_TEMPLATE, null);
    }
    return template;
  }

  @Override
  public FineractLoanDetailsResponse getLoan(final Long loanId) {
    requirePositiveId(loanId, "loanId");
    final FineractLoanDetailsResponse loan =
        execute(
            FineractIntegrationException.Operation.GET_LOAN,
            () ->
                restClient
                    .get()
                    .uri("/loans/{loanId}", loanId)
                    .retrieve()
                    .body(FineractLoanDetailsResponse.class));
    if (loan.getId() == null || !loanId.equals(loan.getId()) || loan.getStatus() == null) {
      throw invalidResponse(FineractIntegrationException.Operation.GET_LOAN, null);
    }
    return loan;
  }

  @Override
  public Optional<FineractLoanDetailsResponse> getLoanByExternalReference(
      final String externalReference) {
    if (externalReference == null || externalReference.isBlank()) {
      throw new IllegalArgumentException("externalReference is required");
    }
    try {
      final FineractLoanDetailsResponse loan =
          execute(
              FineractIntegrationException.Operation.GET_LOAN_BY_EXTERNAL_REFERENCE,
              () ->
                  restClient
                      .get()
                      .uri("/loans/external-id/{externalReference}", externalReference)
                      .retrieve()
                      .body(FineractLoanDetailsResponse.class));
      if (loan.getId() == null || loan.getStatus() == null) {
        throw invalidResponse(
            FineractIntegrationException.Operation.GET_LOAN_BY_EXTERNAL_REFERENCE, null);
      }
      if (loan.getExternalId() != null && !externalReference.equals(loan.getExternalId())) {
        throw invalidResponse(
            FineractIntegrationException.Operation.GET_LOAN_BY_EXTERNAL_REFERENCE, null);
      }
      return Optional.of(loan);
    } catch (FineractIntegrationException exception) {
      if (exception.getClassification() == FineractErrorClassification.NOT_FOUND) {
        return Optional.empty();
      }
      throw exception;
    }
  }

  @Override
  public List<FineractLoanTransactionResponse> getLoanTransactions(final Long loanId) {
    requirePositiveId(loanId, "loanId");
    final FineractLoanDetailsResponse loan =
        execute(
            FineractIntegrationException.Operation.GET_LOAN_TRANSACTIONS,
            () ->
                restClient
                    .get()
                    .uri("/loans/{loanId}?associations=transactions", loanId)
                    .retrieve()
                    .body(FineractLoanDetailsResponse.class));
    if (loan.getId() == null || !loanId.equals(loan.getId())) {
      throw invalidResponse(FineractIntegrationException.Operation.GET_LOAN_TRANSACTIONS, null);
    }
    return loan.getTransactions() == null ? List.of() : List.copyOf(loan.getTransactions());
  }

  @Override
  public Optional<FineractLoanTransactionResponse> getLoanTransactionByExternalId(
      final Long loanId, final String externalTransactionId) {
    requirePositiveId(loanId, "loanId");
    if (externalTransactionId == null || externalTransactionId.isBlank()) {
      throw new IllegalArgumentException("externalTransactionId is required");
    }
    try {
      final FineractLoanTransactionResponse transaction =
          execute(
              FineractIntegrationException.Operation.GET_LOAN_TRANSACTION_BY_EXTERNAL_ID,
              () ->
                  restClient
                      .get()
                      .uri(
                          "/loans/{loanId}/transactions/external-id/{externalTransactionId}",
                          loanId,
                          externalTransactionId)
                      .retrieve()
                      .body(FineractLoanTransactionResponse.class));
      if (transaction.getId() == null || transaction.getId() <= 0) {
        throw invalidResponse(
            FineractIntegrationException.Operation.GET_LOAN_TRANSACTION_BY_EXTERNAL_ID, null);
      }
      return Optional.of(transaction);
    } catch (FineractIntegrationException exception) {
      if (exception.getClassification() == FineractErrorClassification.NOT_FOUND) {
        return Optional.empty();
      }
      throw exception;
    }
  }

  @Override
  public FineractLoanCreateResponse createLoan(final FineractLoanCreateRequest request) {
    final FineractLoanCreateResponse response =
        execute(
            FineractIntegrationException.Operation.CREATE_LOAN,
            () ->
                restClient
                    .post()
                    .uri("/loans")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(FineractLoanCreateResponse.class));
    if (response.getLoanId() == null || response.getLoanId() <= 0) {
      throw invalidResponse(FineractIntegrationException.Operation.CREATE_LOAN, null);
    }
    return response;
  }

  @Override
  public FineractLoanResponse approveLoan(final Long loanId, final FineractLoanRequest request) {
    return executeCommand(
        FineractIntegrationException.Operation.APPROVE_LOAN, loanId, "approve", request);
  }

  @Override
  public FineractLoanResponse disburseLoan(final Long loanId, final FineractLoanRequest request) {
    return executeCommand(
        FineractIntegrationException.Operation.DISBURSE_LOAN, loanId, "disburse", request);
  }

  private FineractLoanResponse executeCommand(
      final FineractIntegrationException.Operation operation,
      final Long loanId,
      final String command,
      final FineractLoanRequest request) {
    requirePositiveId(loanId, "loanId");
    final FineractLoanResponse response =
        execute(
            operation,
            () ->
                restClient
                    .post()
                    .uri("/loans/{loanId}?command={command}", loanId, command)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(FineractLoanResponse.class));
    if ((response.getLoanId() == null || !loanId.equals(response.getLoanId()))
        && (response.getResourceId() == null || !loanId.equals(response.getResourceId()))) {
      throw invalidResponse(operation, null);
    }
    return response;
  }

  private <T> T execute(
      final FineractIntegrationException.Operation operation, final Supplier<T> request) {
    try {
      final T response = request.get();
      if (response == null) {
        throw invalidResponse(operation, null);
      }
      return response;
    } catch (FineractIntegrationException exception) {
      throw exception;
    } catch (RestClientResponseException exception) {
      final ErrorDetails errorDetails = extractErrorDetails(exception.getResponseBodyAsString());
      final FineractStructuredErrorClassifier.ClassificationResult result =
          FineractStructuredErrorClassifier.classify(
              exception.getStatusCode().value(),
              errorDetails.rootCode(),
              errorDetails.nestedCodes(),
              operation);
      final FineractErrorClassification classification = result.classification();
      final String errorCode = result.selectedErrorCode();
      final String correlationId = correlationFrom(exception.getResponseHeaders());
      final FineractIntegrationException failure =
          failure(
              operation,
              exception.getStatusCode().value(),
              classification,
              errorCode,
              result.rootErrorCode(),
              correlationId,
              exception);
      log.warn(
          "Fineract request failed operation={} status={} classification={} rootErrorCode={} errorCode={} correlationId={} retrySafety={}",
          operation,
          failure.getUpstreamStatus(),
          failure.getClassification(),
          failure.getUpstreamRootErrorCode(),
          failure.getUpstreamErrorCode(),
          failure.getCorrelationId(),
          failure.getRetrySafety());
      throw failure;
    } catch (RestClientException exception) {
      final FineractErrorClassification classification = classifyTransport(exception);
      final FineractIntegrationException failure =
          failure(operation, null, classification, null, null, null, exception);
      log.warn(
          "Fineract transport failed operation={} classification={} retrySafety={}",
          operation,
          failure.getClassification(),
          failure.getRetrySafety());
      throw failure;
    }
  }

  private FineractIntegrationException failure(
      final FineractIntegrationException.Operation operation,
      final Integer status,
      final FineractErrorClassification classification,
      final String errorCode,
      final String rootErrorCode,
      final String responseCorrelationId,
      final Throwable cause) {
    final String correlationId =
        safeCorrelationId(
            responseCorrelationId == null
                ? MDC.get(CorrelationIdFilter.MDC_KEY)
                : responseCorrelationId);
    return new FineractIntegrationException(
        operation,
        status,
        classification,
        errorCode,
        rootErrorCode,
        correlationId,
        retrySafety(operation, status, classification),
        cause);
  }

  private FineractIntegrationException invalidResponse(
      final FineractIntegrationException.Operation operation, final Throwable cause) {
    return failure(
        operation, null, FineractErrorClassification.INVALID_RESPONSE, null, null, null, cause);
  }

  private static FineractErrorClassification classifyTransport(final Throwable exception) {
    Throwable cause = exception;
    while (cause != null) {
      if (cause instanceof java.net.SocketTimeoutException
          || cause instanceof java.util.concurrent.TimeoutException) {
        return FineractErrorClassification.TIMEOUT;
      }
      if (cause instanceof javax.net.ssl.SSLException) {
        return FineractErrorClassification.TLS_FAILURE;
      }
      if (cause instanceof HttpMessageConversionException) {
        return FineractErrorClassification.INVALID_RESPONSE;
      }
      if (cause instanceof java.net.ConnectException) {
        return FineractErrorClassification.CONNECTION_FAILURE;
      }
      cause = cause.getCause();
    }
    return exception instanceof ResourceAccessException
        ? FineractErrorClassification.CONNECTION_FAILURE
        : FineractErrorClassification.UNEXPECTED_RESPONSE;
  }

  private static FineractRetrySafety retrySafety(
      final FineractIntegrationException.Operation operation,
      final Integer status,
      final FineractErrorClassification classification) {
    if (isFinancialPost(operation)) {
      return FineractRetrySafety.RECONCILE_BEFORE_RETRY;
    }
    if (isRead(operation)) {
      return FineractRetrySafety.SAFE_TO_RETRY;
    }
    if (classification == FineractErrorClassification.VALIDATION
        || classification == FineractErrorClassification.AUTHENTICATION
        || classification == FineractErrorClassification.AUTHORIZATION
        || classification == FineractErrorClassification.NOT_FOUND) {
      return FineractRetrySafety.DO_NOT_RETRY;
    }
    if (classification == FineractErrorClassification.CONFLICT
        || classification == FineractErrorClassification.RATE_LIMITED
        || classification == FineractErrorClassification.SERVER_ERROR
        || classification == FineractErrorClassification.TIMEOUT
        || classification == FineractErrorClassification.CONNECTION_FAILURE
        || classification == FineractErrorClassification.TLS_FAILURE
        || classification == FineractErrorClassification.INVALID_RESPONSE
        || status == null) {
      return FineractRetrySafety.RECONCILE_BEFORE_RETRY;
    }
    return FineractRetrySafety.DO_NOT_RETRY;
  }

  private static boolean isRead(final FineractIntegrationException.Operation operation) {
    return switch (operation) {
      case GET_LOAN_PRODUCT,
          GET_LOAN_PRODUCT_TEMPLATE,
          GET_CLIENT,
          GET_LOAN_APPLICATION_TEMPLATE,
          GET_LOAN,
          GET_LOAN_BY_EXTERNAL_REFERENCE,
          GET_LOAN_TRANSACTIONS,
          GET_LOAN_TRANSACTION_BY_EXTERNAL_ID ->
          true;
      default -> false;
    };
  }

  private static boolean isFinancialPost(final FineractIntegrationException.Operation operation) {
    return operation == FineractIntegrationException.Operation.CREATE_LOAN
        || operation == FineractIntegrationException.Operation.APPROVE_LOAN
        || operation == FineractIntegrationException.Operation.DISBURSE_LOAN;
  }

  private ErrorDetails extractErrorDetails(final String responseBody) {
    if (responseBody == null || responseBody.isBlank()) {
      return new ErrorDetails(null, List.of());
    }
    try {
      final JsonNode root = objectMapper.readTree(responseBody);
      String rootCode = safeCode(root.path("userMessageGlobalisationCode").asText(null));
      if (rootCode == null) {
        rootCode = safeCode(root.path("code").asText(null));
      }
      final List<String> nestedCodes = new ArrayList<>();
      final JsonNode errors = root.path("errors");
      if (errors.isArray()) {
        for (final JsonNode error : errors) {
          final String globalisationCode =
              safeCode(error.path("userMessageGlobalisationCode").asText(null));
          final String code = safeCode(error.path("code").asText(null));
          if (globalisationCode != null) {
            nestedCodes.add(globalisationCode);
          }
          if (code != null && !code.equals(globalisationCode)) {
            nestedCodes.add(code);
          }
        }
      }
      return new ErrorDetails(rootCode, nestedCodes.stream().distinct().sorted().toList());
    } catch (Exception ignored) {
      return new ErrorDetails(null, List.of());
    }
  }

  private record ErrorDetails(String rootCode, List<String> nestedCodes) {}

  private static String safeCode(final String code) {
    return code != null && code.matches("[A-Za-z0-9_.:-]{1,120}") ? code : null;
  }

  private static String correlationFrom(final HttpHeaders headers) {
    if (headers == null) {
      return null;
    }
    final String correlationId = headers.getFirst(CORRELATION_HEADER);
    return correlationId == null ? headers.getFirst("X-Request-Id") : correlationId;
  }

  private static String safeCorrelationId(final String correlationId) {
    return correlationId != null && correlationId.matches(CORRELATION_PATTERN)
        ? correlationId
        : null;
  }

  private static void requirePositiveId(final Long id, final String fieldName) {
    if (id == null || id <= 0) {
      throw new IllegalArgumentException(fieldName + " must be positive");
    }
  }

  private static String basicAuthHeader(final FineractClientProperties properties) {
    final String credentials = properties.getUsername() + ":" + properties.getPassword();
    return "Basic "
        + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
  }
}
