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

package org.apache.fineract.los.domain;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.junit.jupiter.api.Test;

class LoanApplicationDatePolicyTest {

  @Test
  void expectedDisbursementDateCannotChangeOnceRecorded() {
    final LoanApplication application = application(LoanApplicationStatus.DRAFT);
    application.setExpectedDisbursementDate(LocalDate.of(2026, 12, 20));

    assertThatThrownBy(() -> application.setExpectedDisbursementDate(LocalDate.of(2026, 12, 21)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("immutable");
  }

  @Test
  void submittedDateCannotChangeAfterApproval() {
    final LoanApplication application = application(LoanApplicationStatus.SUBMITTED);
    application.setSubmittedAt(java.time.LocalDateTime.of(2026, 12, 1, 10, 30));
    application.setStatus(LoanApplicationStatus.APPROVED);

    assertThatThrownBy(
            () -> application.setSubmittedAt(java.time.LocalDateTime.of(2026, 12, 2, 10, 30)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void actualDateCannotBeRecordedBeforeVerifiedDisbursedTransition() {
    final LoanApplication application = application(LoanApplicationStatus.APPROVED);

    assertThatThrownBy(() -> application.setActualDisbursementDate(LocalDate.of(2026, 12, 20)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("verified DISBURSED transition");
  }

  private static LoanApplication application(final LoanApplicationStatus status) {
    final LoanApplication application = new LoanApplication();
    application.setStatus(status);
    return application;
  }
}
