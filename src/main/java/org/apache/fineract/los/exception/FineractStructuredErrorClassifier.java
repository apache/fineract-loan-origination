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

package org.apache.fineract.los.exception;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/**
 * Classifies only explicitly recognized Fineract error codes; status-only fallbacks stay cautious.
 */
public final class FineractStructuredErrorClassifier {

  private FineractStructuredErrorClassifier() {}

  public static FineractErrorClassification classify(
      final int status,
      final String errorCode,
      final FineractIntegrationException.Operation operation) {
    return classify(status, errorCode, List.of(), operation).classification();
  }

  public static ClassificationResult classify(
      final int status,
      final String rootCode,
      final List<String> nestedCodes,
      final FineractIntegrationException.Operation operation) {
    final String safeRootCode = safeCode(rootCode);
    final List<String> safeNestedCodes =
        nestedCodes == null
            ? List.of()
            : new ArrayList<>(
                new TreeSet<>(
                    nestedCodes.stream()
                        .map(FineractStructuredErrorClassifier::safeCode)
                        .filter(code -> code != null)
                        .toList()));

    final List<CodeClassification> classifiedNested =
        safeNestedCodes.stream()
            .map(code -> new CodeClassification(code, classifyCode(code, operation)))
            .filter(entry -> entry.classification() != null)
            .sorted(
                Comparator.comparingInt(
                        (CodeClassification entry) -> priority(entry.classification()))
                    .thenComparing(CodeClassification::code))
            .toList();
    if (!classifiedNested.isEmpty()) {
      final CodeClassification selected = classifiedNested.get(0);
      return new ClassificationResult(selected.classification(), selected.code(), safeRootCode);
    }

    final FineractErrorClassification rootClassification = classifyCode(safeRootCode, operation);
    if (rootClassification != null) {
      return new ClassificationResult(rootClassification, safeRootCode, safeRootCode);
    }

    final String selectedCode = safeNestedCodes.isEmpty() ? safeRootCode : safeNestedCodes.get(0);
    return new ClassificationResult(classifyStatus(status), selectedCode, safeRootCode);
  }

  private static FineractErrorClassification classifyStatus(final int status) {
    return switch (status) {
      case 400 -> FineractErrorClassification.VALIDATION;
      case 401 -> FineractErrorClassification.AUTHENTICATION;
      // A Fineract 403 can represent permissions, duplicates, state or domain rules.
      case 403 -> FineractErrorClassification.UNEXPECTED_RESPONSE;
      case 404 -> FineractErrorClassification.NOT_FOUND;
      case 409 -> FineractErrorClassification.CONFLICT;
      case 429 -> FineractErrorClassification.RATE_LIMITED;
      default ->
          status >= 500
              ? FineractErrorClassification.SERVER_ERROR
              : FineractErrorClassification.UNEXPECTED_RESPONSE;
    };
  }

  private static FineractErrorClassification classifyCode(
      final String code, final FineractIntegrationException.Operation operation) {
    if (code == null) {
      return null;
    }
    return switch (code) {
      case "error.msg.loan.duplicate.externalId",
          "validation.msg.loan.transaction.externalId.value.must.be.unique" ->
          isFinancialPost(operation) ? FineractErrorClassification.DUPLICATE_EXTERNAL_ID : null;
      case "error.msg.not.authorized" -> FineractErrorClassification.AUTHORIZATION;
      case "error.msg.loan.disbursal.account.is.not.approve.not.disbursed.state",
          "error.msg.loan.disbursal.cannot.be.before.approval.date" ->
          FineractErrorClassification.INVALID_STATE;
      case "error.msg.actual.disbursement.date.does.not.match.with.expected.disbursal.date",
          "error.msg.loan.application.disbursement.date.on.non.working.day",
          "error.msg.loan.application.disbursement.date.on.holiday",
          "error.msg.loan.application.disbursement.date.do.not.match.meeting.date",
          "error.msg.loan.actualdisbursementdate.before.submittedDate" ->
          FineractErrorClassification.DOMAIN_RULE;
      case "error.msg.not.authenticated", "error.msg.invalid.tenant.identifier" ->
          FineractErrorClassification.AUTHENTICATION;
      default -> null;
    };
  }

  private static int priority(final FineractErrorClassification classification) {
    return switch (classification) {
      case DUPLICATE_EXTERNAL_ID -> 0;
      case AUTHENTICATION -> 1;
      case AUTHORIZATION -> 2;
      case INVALID_STATE -> 3;
      case DOMAIN_RULE -> 4;
      default -> 5;
    };
  }

  private static String safeCode(final String code) {
    return code != null && code.matches("[A-Za-z0-9_.:-]{1,120}") ? code : null;
  }

  private static boolean isFinancialPost(final FineractIntegrationException.Operation operation) {
    return operation == FineractIntegrationException.Operation.CREATE_LOAN
        || operation == FineractIntegrationException.Operation.APPROVE_LOAN
        || operation == FineractIntegrationException.Operation.DISBURSE_LOAN;
  }

  public record ClassificationResult(
      FineractErrorClassification classification, String selectedErrorCode, String rootErrorCode) {}

  private record CodeClassification(String code, FineractErrorClassification classification) {}
}
