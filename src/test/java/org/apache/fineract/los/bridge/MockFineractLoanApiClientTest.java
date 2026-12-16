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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import org.apache.fineract.los.bridge.dto.FineractLoanCreateRequest;
import org.apache.fineract.los.bridge.dto.FineractLoanRequest;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class MockFineractLoanApiClientTest {

  private static final String NEXT_ID_SQL = "SELECT nextval('mock_fineract_loan_id_seq')";

  @Test
  void createLoanRequestsAnIdFromJdbcTemplateAndReturnsIt() {
    final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    when(jdbcTemplate.queryForObject(NEXT_ID_SQL, Long.class))
        .thenReturn(100001L, 100002L, 100003L);
    final FineractLoanCreateRequest request =
        FineractLoanCreateRequest.builder()
            .clientId(1L)
            .productId(1L)
            .principal(BigDecimal.valueOf(100))
            .build();

    final MockFineractLoanApiClient firstInstance = new MockFineractLoanApiClient(jdbcTemplate);
    final MockFineractLoanApiClient restartedInstance = new MockFineractLoanApiClient(jdbcTemplate);

    assertThat(firstInstance.createLoan(request).getLoanId()).isEqualTo(100001L);
    assertThat(firstInstance.createLoan(request).getLoanId()).isEqualTo(100002L);
    assertThat(restartedInstance.createLoan(request).getLoanId()).isEqualTo(100003L);
    verify(jdbcTemplate, org.mockito.Mockito.times(3)).queryForObject(NEXT_ID_SQL, Long.class);
  }

  @Test
  void readOperationsReflectMockLifecycleWithoutChangingWriteResponses() {
    final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    when(jdbcTemplate.queryForObject(NEXT_ID_SQL, Long.class)).thenReturn(9001L);
    final MockFineractLoanApiClient client = new MockFineractLoanApiClient(jdbcTemplate);
    final FineractLoanCreateRequest createRequest =
        FineractLoanCreateRequest.builder()
            .clientId(42L)
            .productId(17L)
            .principal(new BigDecimal("100.00"))
            .build();

    final var created = client.createLoan(createRequest);

    assertThat(created.getLoanId()).isEqualTo(9001L);
    assertThat(client.getLoanProductById(17L).getId()).isEqualTo(17L);
    assertThat(client.getLoanProductById(17L).getPrincipal()).isNull();
    assertThat(client.getLoanApplicationTemplate(42L, 17L).getProductId()).isEqualTo(17L);
    assertThat(client.getLoan(9001L).getStatus().getCode())
        .isEqualTo("loanStatusType.submitted.and.pending.approval");

    final FineractLoanRequest dateRequest =
        FineractLoanRequest.builder()
            .approvedOnDate("03 December 2026")
            .actualDisbursementDate("03 December 2026")
            .transactionAmount(new BigDecimal("100.00"))
            .externalId("LOS-DISB-operation-1")
            .build();
    assertThat(client.approveLoan(9001L, dateRequest).getLoanId()).isEqualTo(9001L);
    assertThat(client.getLoan(9001L).getStatus().getCode()).isEqualTo("loanStatusType.approved");
    assertThat(client.disburseLoan(9001L, dateRequest).getLoanId()).isEqualTo(9001L);
    assertThat(client.getLoan(9001L).getStatus().getCode()).isEqualTo("loanStatusType.active");
    assertThat(client.getLoanTransactions(9001L)).hasSize(1);
    assertThat(client.getLoanTransactions(9001L).getFirst().getType().getDisbursement()).isTrue();
    assertThat(
            client
                .getLoanTransactionByExternalId(9001L, "LOS-DISB-operation-1")
                .orElseThrow()
                .getExternalId())
        .isEqualTo("LOS-DISB-operation-1");
    assertThat(client.getLoanTransactionByExternalId(9001L, "LOS-DISB-absent")).isEmpty();
    assertThat(client.getLoanByExternalReference("not-present")).isEmpty();
    assertThatThrownBy(() -> client.getLoan(9002L)).isInstanceOf(IllegalArgumentException.class);
  }
}
