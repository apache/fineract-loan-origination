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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FineractStructuredErrorClassifierTest {

  @ParameterizedTest
  @CsvSource({
    "403,error.msg.loan.duplicate.externalId,CREATE_LOAN,DUPLICATE_EXTERNAL_ID",
    "400,validation.msg.loan.transaction.externalId.value.must.be.unique,DISBURSE_LOAN,DUPLICATE_EXTERNAL_ID",
    "401,error.msg.not.authenticated,CREATE_LOAN,AUTHENTICATION",
    "401,error.msg.invalid.tenant.identifier,CREATE_LOAN,AUTHENTICATION",
    "403,error.msg.not.authorized,APPROVE_LOAN,AUTHORIZATION",
    "400,error.msg.loan.disbursal.account.is.not.approve.not.disbursed.state,DISBURSE_LOAN,INVALID_STATE",
    "403,error.msg.loan.disbursal.cannot.be.before.approval.date,DISBURSE_LOAN,INVALID_STATE",
    "403,error.msg.actual.disbursement.date.does.not.match.with.expected.disbursal.date,DISBURSE_LOAN,DOMAIN_RULE",
    "403,error.msg.loan.application.disbursement.date.on.non.working.day,DISBURSE_LOAN,DOMAIN_RULE",
    "403,error.msg.loan.application.disbursement.date.on.holiday,DISBURSE_LOAN,DOMAIN_RULE",
    "403,error.msg.loan.application.disbursement.date.do.not.match.meeting.date,DISBURSE_LOAN,DOMAIN_RULE",
    "403,error.msg.loan.actualdisbursementdate.before.submittedDate,DISBURSE_LOAN,DOMAIN_RULE"
  })
  void classifiesExactFineractIdentifiers(
      final int status,
      final String code,
      final String operationName,
      final String expectedClassification) {
    final var result =
        FineractStructuredErrorClassifier.classify(
            status, code, List.of(), FineractIntegrationException.Operation.valueOf(operationName));

    assertThat(result.classification().name()).isEqualTo(expectedClassification);
    assertThat(result.selectedErrorCode()).isEqualTo(code);
    assertThat(result.rootErrorCode()).isEqualTo(code);
  }

  @ParameterizedTest
  @CsvSource({"400,VALIDATION", "403,UNEXPECTED_RESPONSE"})
  void unknownCodesRemainConservative(final int status, final String expectedClassification) {
    final var result =
        FineractStructuredErrorClassifier.classify(
            status,
            "error.msg.unmapped",
            List.of(),
            FineractIntegrationException.Operation.DISBURSE_LOAN);

    assertThat(result.classification().name()).isEqualTo(expectedClassification);
    assertThat(result.selectedErrorCode()).isEqualTo("error.msg.unmapped");
  }

  @ParameterizedTest
  @CsvSource({
    "validation.msg.validation.errors.exist,validation.msg.loan.transaction.externalId.value.must.be.unique,DUPLICATE_EXTERNAL_ID",
    "validation.msg.domain.rule.violation,error.msg.loan.disbursal.cannot.be.before.approval.date,INVALID_STATE"
  })
  void nestedSpecificCodePrecedesGenericRoot(
      final String rootCode, final String nestedCode, final String expectedClassification) {
    final var result =
        FineractStructuredErrorClassifier.classify(
            400,
            rootCode,
            List.of(nestedCode),
            FineractIntegrationException.Operation.DISBURSE_LOAN);

    assertThat(result.classification().name()).isEqualTo(expectedClassification);
    assertThat(result.selectedErrorCode()).isEqualTo(nestedCode);
    assertThat(result.rootErrorCode()).isEqualTo(rootCode);
  }

  @ParameterizedTest
  @CsvSource({
    "error.msg.loan.disbursal.cannot.be.before.approval.date,error.msg.actual.disbursement.date.does.not.match.with.expected.disbursal.date",
    "error.msg.actual.disbursement.date.does.not.match.with.expected.disbursal.date,error.msg.loan.disbursal.cannot.be.before.approval.date"
  })
  void nestedClassificationIsStableRegardlessOfResponseOrder(
      final String firstCode, final String secondCode) {
    final var result =
        FineractStructuredErrorClassifier.classify(
            403,
            "validation.msg.domain.rule.violation",
            List.of(firstCode, secondCode),
            FineractIntegrationException.Operation.DISBURSE_LOAN);

    assertThat(result.classification()).isEqualTo(FineractErrorClassification.INVALID_STATE);
    assertThat(result.selectedErrorCode())
        .isEqualTo("error.msg.loan.disbursal.cannot.be.before.approval.date");
  }
}
