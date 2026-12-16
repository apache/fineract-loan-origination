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

package org.apache.fineract.los.exception;

import org.springframework.web.client.RestClientException;

/** Safe internal failure carrying classified upstream diagnostics without raw response data. */
public class FineractIntegrationException extends RestClientException {

  public enum Operation {
    CREATE_LOAN,
    APPROVE_LOAN,
    DISBURSE_LOAN,
    GET_LOAN_PRODUCT,
    GET_LOAN_PRODUCT_TEMPLATE,
    GET_CLIENT,
    GET_LOAN_APPLICATION_TEMPLATE,
    GET_LOAN,
    GET_LOAN_BY_EXTERNAL_REFERENCE,
    GET_LOAN_TRANSACTIONS,
    GET_LOAN_TRANSACTION_BY_EXTERNAL_ID
  }

  private final Operation operation;
  private final Integer upstreamStatus;
  private final FineractErrorClassification classification;
  private final String upstreamErrorCode;
  private final String upstreamRootErrorCode;
  private final String correlationId;
  private final FineractRetrySafety retrySafety;

  public FineractIntegrationException(
      final Operation operation,
      final Integer upstreamStatus,
      final FineractErrorClassification classification,
      final String upstreamErrorCode,
      final String correlationId,
      final FineractRetrySafety retrySafety,
      final Throwable cause) {
    this(
        operation,
        upstreamStatus,
        classification,
        upstreamErrorCode,
        null,
        correlationId,
        retrySafety,
        cause);
  }

  public FineractIntegrationException(
      final Operation operation,
      final Integer upstreamStatus,
      final FineractErrorClassification classification,
      final String upstreamErrorCode,
      final String upstreamRootErrorCode,
      final String correlationId,
      final FineractRetrySafety retrySafety,
      final Throwable cause) {
    super(safeMessage(operation, classification), cause);
    this.operation = operation;
    this.upstreamStatus = upstreamStatus;
    this.classification = classification;
    this.upstreamErrorCode = upstreamErrorCode;
    this.upstreamRootErrorCode = upstreamRootErrorCode;
    this.correlationId = correlationId;
    this.retrySafety = retrySafety;
  }

  public FineractIntegrationException(
      final String applicationRef, final Operation operation, final Throwable cause) {
    this(
        copyOperation(operation, cause),
        copyStatus(cause),
        copyClassification(cause),
        copyErrorCode(cause),
        copyRootErrorCode(cause),
        copyCorrelationId(cause),
        copyRetrySafety(cause),
        cause);
  }

  public FineractIntegrationException(final String applicationRef, final Throwable cause) {
    this(applicationRef, Operation.CREATE_LOAN, cause);
  }

  public Operation getOperation() {
    return operation;
  }

  public Integer getUpstreamStatus() {
    return upstreamStatus;
  }

  public FineractErrorClassification getClassification() {
    return classification;
  }

  public String getUpstreamErrorCode() {
    return upstreamErrorCode;
  }

  public String getUpstreamRootErrorCode() {
    return upstreamRootErrorCode;
  }

  public String getCorrelationId() {
    return correlationId;
  }

  public FineractRetrySafety getRetrySafety() {
    return retrySafety;
  }

  private static String safeMessage(
      final Operation operation, final FineractErrorClassification classification) {
    return "Fineract " + operation.name() + " failed (" + classification.name() + ").";
  }

  private static FineractIntegrationException nested(final Throwable cause) {
    Throwable current = cause;
    while (current != null) {
      if (current instanceof FineractIntegrationException integrationException) {
        return integrationException;
      }
      current = current.getCause();
    }
    return null;
  }

  private static Operation copyOperation(final Operation fallback, final Throwable cause) {
    final FineractIntegrationException nested = nested(cause);
    return nested == null ? fallback : nested.operation;
  }

  private static Integer copyStatus(final Throwable cause) {
    final FineractIntegrationException nested = nested(cause);
    return nested == null ? null : nested.upstreamStatus;
  }

  private static FineractErrorClassification copyClassification(final Throwable cause) {
    final FineractIntegrationException nested = nested(cause);
    return nested == null ? FineractErrorClassification.UNEXPECTED_RESPONSE : nested.classification;
  }

  private static String copyErrorCode(final Throwable cause) {
    final FineractIntegrationException nested = nested(cause);
    return nested == null ? null : nested.upstreamErrorCode;
  }

  private static String copyRootErrorCode(final Throwable cause) {
    final FineractIntegrationException nested = nested(cause);
    return nested == null ? null : nested.upstreamRootErrorCode;
  }

  private static String copyCorrelationId(final Throwable cause) {
    final FineractIntegrationException nested = nested(cause);
    return nested == null ? null : nested.correlationId;
  }

  private static FineractRetrySafety copyRetrySafety(final Throwable cause) {
    final FineractIntegrationException nested = nested(cause);
    return nested == null ? FineractRetrySafety.DO_NOT_RETRY : nested.retrySafety;
  }
}
