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

import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
@TestPropertySource(
    properties = {
      "los.deployment.environment=test",
      "spring.flyway.target=9",
      "spring.jpa.hibernate.ddl-auto=none"
    })
class MockFineractLoanIdMigrationIT {

  private static final long EXISTING_FINERACT_LOAN_ID = 123456L;

  @Container @ServiceConnection
  static PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>("postgres:15-alpine")
          .withDatabaseName("los_mock_id_migration_test")
          .withUsername("test")
          .withPassword("test");

  @Autowired private DataSource dataSource;

  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  void upgradeFromV9PreservesExistingOperationRowsAndStartsLoanIdSequence() {
    jdbcTemplate.update(
        "INSERT INTO loan_application "
            + "(application_ref, status, requested_amount, currency, tenant_id, fineract_loan_id, "
            + "fineract_integration_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
        "existing-loan-before-v10",
        "DISBURSED",
        100.00,
        "USD",
        "tenant-a",
        EXISTING_FINERACT_LOAN_ID,
        "LOAN_DISBURSED");

    final Long applicationId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM loan_application WHERE application_ref = ?",
            Long.class,
            "existing-loan-before-v10");
    final UUID operationId = UUID.randomUUID();
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .schemas("public")
        .defaultSchema("public")
        .target("12")
        .load()
        .migrate();
    jdbcTemplate.update(
        "INSERT INTO fineract_disbursement_operation "
            + "(id, tenant_id, loan_application_id, application_ref, external_reference, "
            + "operation_state, current_step, fencing_token, version) "
            + "VALUES (?, ?, ?, ?, ?, 'READY', 'VALIDATE_PRODUCT', 0, 0)",
        operationId,
        "tenant-a",
        applicationId,
        "existing-loan-before-v10",
        "LOS-" + operationId);

    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .schemas("public")
        .defaultSchema("public")
        .load()
        .migrate();

    assertThat(
            jdbcTemplate.queryForObject("SELECT nextval('mock_fineract_loan_id_seq')", Long.class))
        .isEqualTo(EXISTING_FINERACT_LOAN_ID + 1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT disbursement_transaction_external_id "
                    + "FROM fineract_disbursement_operation WHERE id = ?",
                String.class,
                operationId))
        .isNull();
  }
}
