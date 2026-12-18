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

package org.apache.fineract.los.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.apache.fineract.los.domain.DisbursementOperation;
import org.apache.fineract.los.domain.DisbursementOperationAttempt;
import org.apache.fineract.los.domain.DisbursementOperationAttemptEvent;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.DisbursementAttemptState;
import org.apache.fineract.los.domain.enums.DisbursementErrorClassification;
import org.apache.fineract.los.domain.enums.DisbursementLeaseMode;
import org.apache.fineract.los.domain.enums.DisbursementOperationState;
import org.apache.fineract.los.domain.enums.DisbursementOperationStep;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** PostgreSQL-backed persistence, migration, append-only, and claim race tests. */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
@TestPropertySource(
    properties = {"los.deployment.environment=test", "los.fineract.mock-enabled=true"})
class DisbursementOperationRepositoryIT {

  @Container @ServiceConnection
  static PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>("postgres:15-alpine")
          .withDatabaseName("los_disbursement_operation_test")
          .withUsername("test")
          .withPassword("test");

  @Autowired private DisbursementOperationRepository operationRepository;
  @Autowired private DisbursementOperationAttemptRepository attemptRepository;
  @Autowired private DisbursementOperationAttemptEventRepository eventRepository;
  @Autowired private LoanApplicationRepository loanApplicationRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  void operationIdentityUniquenessAndTenantIsolationAreEnforced() {
    final LoanApplication application = saveApplication("identity");
    final DisbursementOperation operation = saveOperation(application);
    assertThat(operation.getExternalReference()).isEqualTo("LOS-" + operation.getId());
    assertThat(operationRepository.findByIdAndTenantId(operation.getId(), "tenant-a")).isPresent();
    assertThat(operationRepository.findByIdAndTenantId(operation.getId(), "tenant-b")).isEmpty();

    assertThatThrownBy(() -> operationRepository.saveAndFlush(operation(application)))
        .isInstanceOf(DataAccessException.class);
    final LoanApplication other = saveApplication("external-unique");
    final DisbursementOperation otherOperation = saveOperation(other);
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "UPDATE fineract_disbursement_operation SET external_reference = ? WHERE id = ?",
                    operation.getExternalReference(),
                    otherOperation.getId()))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void transactionExternalIdIsGloballyUniqueWhileNullsRemainAllowed() {
    final LoanApplication tenantA = saveApplication("transaction-id-a", "tenant-a");
    final LoanApplication tenantB = saveApplication("transaction-id-b", "tenant-b");
    final LoanApplication tenantASecond = saveApplication("transaction-id-a-second", "tenant-a");
    final String externalId = "LOS-DISB-" + UUID.randomUUID();

    insertOperation(tenantA, externalId);
    assertThatThrownBy(() -> insertOperation(tenantB, externalId))
        .isInstanceOf(DataIntegrityViolationException.class);
    insertOperation(tenantB, "LOS-DISB-" + UUID.randomUUID());
    insertOperation(tenantASecond, null);
    insertOperation(saveApplication("transaction-id-null-b", "tenant-b"), null);
  }

  @Test
  void transactionExternalIdTriggerAllowsOtherUpdatesAndRejectsIdentityChanges() {
    final LoanApplication application = saveApplication("transaction-id-immutable", "tenant-a");
    final String externalId = "LOS-DISB-" + UUID.randomUUID();
    final UUID operationId = insertOperation(application, externalId);

    assertThat(
            jdbcTemplate.update(
                "UPDATE fineract_disbursement_operation SET updated_at = clock_timestamp() WHERE id = ?",
                operationId))
        .isEqualTo(1);
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "UPDATE fineract_disbursement_operation SET disbursement_transaction_external_id = ? WHERE id = ?",
                    "LOS-DISB-" + UUID.randomUUID(),
                    operationId))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("disbursement transaction external ID is immutable");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT disbursement_transaction_external_id FROM fineract_disbursement_operation WHERE id = ?",
                String.class,
                operationId))
        .isEqualTo(externalId);
  }

  @Test
  void legacyNullTransactionIdentityCanBeAssignedOnlyByFencedPreDisbursementRecovery() {
    final LoanApplication application = saveApplication("legacy-null-identity");
    final UUID operationId = insertOperation(application, null);
    final UUID firstOwner = UUID.randomUUID();
    assertThat(operationRepository.claimInitialExecution(operationId, "tenant-a", firstOwner, 60))
        .isEqualTo(1);
    assertThat(
            operationRepository.releaseForReconciliation(
                operationId, "tenant-a", firstOwner, 1, DisbursementOperationStep.VALIDATE_PRODUCT))
        .isEqualTo(1);
    final UUID recoveryOwner = UUID.randomUUID();
    assertThat(
            operationRepository.claimForReconciliation(
                operationId,
                "tenant-a",
                DisbursementOperationStep.VALIDATE_PRODUCT,
                recoveryOwner,
                60))
        .isEqualTo(1);
    final DisbursementOperation recovered =
        operationRepository.findByIdAndTenantId(operationId, "tenant-a").orElseThrow();

    assertThat(
            operationRepository.assignLegacyTransactionExternalId(
                operationId,
                "tenant-a",
                recoveryOwner,
                recovered.getFencingToken(),
                DisbursementOperationStep.VALIDATE_PRODUCT))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT disbursement_transaction_external_id FROM fineract_disbursement_operation WHERE id = ?",
                String.class,
                operationId))
        .isEqualTo("LOS-DISB-" + operationId);
    assertThat(
            operationRepository.assignLegacyTransactionExternalId(
                operationId,
                "tenant-a",
                recoveryOwner,
                recovered.getFencingToken(),
                DisbursementOperationStep.VALIDATE_PRODUCT))
        .isZero();
  }

  @Test
  void competingInitialClaimsHaveExactlyOneWinner() throws Exception {
    final DisbursementOperation operation = saveOperation(saveApplication("claim-race"));
    final CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      final var a = executor.submit(() -> claimAfter(start, operation, UUID.randomUUID()));
      final var b = executor.submit(() -> claimAfter(start, operation, UUID.randomUUID()));
      start.countDown();
      assertThat(a.get() + b.get()).isEqualTo(1);
    }
    assertThat(load(operation).getFencingToken()).isEqualTo(1L);
  }

  @Test
  void concurrentOperationCreationHasOneWinnerPerTenantAndApplication() throws Exception {
    final LoanApplication application = saveApplication("creation-race");
    final CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      final var a = executor.submit(() -> createAfter(start, application));
      final var b = executor.submit(() -> createAfter(start, application));
      start.countDown();
      assertThat(a.get() + b.get()).isEqualTo(1);
    }
  }

  @Test
  void leaseRenewalRequiresCurrentFenceOwnerAndUnexpiredLease() {
    final DisbursementOperation operation = saveOperation(saveApplication("renew-lease"));
    final UUID owner = UUID.randomUUID();
    assertThat(operationRepository.claimInitialExecution(operation.getId(), "tenant-a", owner, 60))
        .isEqualTo(1);
    assertThat(operationRepository.renewExecutionLease(operation.getId(), "tenant-a", owner, 0, 60))
        .isZero();
    assertThat(operationRepository.renewExecutionLease(operation.getId(), "tenant-a", owner, 1, 60))
        .isEqualTo(1);
  }

  @Test
  void recoveryStatesAndTerminalStatesCannotBeClaimedForExecution() {
    final DisbursementOperation operation = saveOperation(saveApplication("denied-state"));
    final UUID owner = UUID.randomUUID();
    assertThat(operationRepository.claimInitialExecution(operation.getId(), "tenant-a", owner, 60))
        .isEqualTo(1);
    assertThat(
            operationRepository.advanceSuccessfulExecutionStep(
                operation.getId(),
                "tenant-a",
                owner,
                1,
                DisbursementOperationStep.VALIDATE_PRODUCT,
                null))
        .isEqualTo(1);
    assertThat(
            operationRepository.claimNextExecution(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                UUID.randomUUID(),
                60))
        .isEqualTo(1);
    expireLease(operation);
    assertThat(
            operationRepository.claimForReconciliation(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                UUID.randomUUID(),
                60))
        .isEqualTo(1);
    assertThat(
            operationRepository.claimNextExecution(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                UUID.randomUUID(),
                60))
        .isZero();
    assertThat(
            operationRepository.requireOperatorAction(
                operation.getId(),
                "tenant-a",
                load(operation).getLeaseOwner(),
                load(operation).getFencingToken(),
                DisbursementOperationStep.CREATE_LOAN))
        .isEqualTo(1);
    assertThat(
            operationRepository.claimNextExecution(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                UUID.randomUUID(),
                60))
        .isZero();

    final DisbursementOperation terminal = saveOperation(saveApplication("failed-terminal"));
    final UUID terminalOwner = UUID.randomUUID();
    assertThat(
            operationRepository.claimInitialExecution(
                terminal.getId(), "tenant-a", terminalOwner, 60))
        .isEqualTo(1);
    assertThat(
            operationRepository.failDefinitively(
                terminal.getId(),
                "tenant-a",
                terminalOwner,
                1,
                DisbursementOperationStep.VALIDATE_PRODUCT))
        .isEqualTo(1);
    assertThat(
            operationRepository.claimInitialExecution(
                terminal.getId(), "tenant-a", UUID.randomUUID(), 60))
        .isZero();
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "UPDATE fineract_disbursement_operation SET operation_state='IN_PROGRESS' WHERE id=?",
                    terminal.getId()))
        .isInstanceOf(DataAccessException.class);

    final DisbursementOperation completed = saveOperation(saveApplication("completed-terminal"));
    completeOperation(completed);
    assertThat(
            operationRepository.claimNextExecution(
                completed.getId(),
                "tenant-a",
                DisbursementOperationStep.VERIFY_DISBURSEMENT,
                UUID.randomUUID(),
                60))
        .isZero();
  }

  @Test
  void expiredLeaseRequiresDifferentOwnerReconciliationAndFenceRejectsStaleWorker()
      throws Exception {
    final DisbursementOperation operation = saveOperation(saveApplication("fence-isolation"));
    final UUID workerA = UUID.randomUUID();
    assertThat(operationRepository.claimInitialExecution(operation.getId(), "tenant-a", workerA, 1))
        .isEqualTo(1);
    assertThat(
            operationRepository.advanceSuccessfulExecutionStep(
                operation.getId(),
                "tenant-a",
                workerA,
                1,
                DisbursementOperationStep.VALIDATE_PRODUCT,
                null))
        .isEqualTo(1);
    assertThat(
            operationRepository.claimNextExecution(
                operation.getId(), "tenant-a", DisbursementOperationStep.CREATE_LOAN, workerA, 1))
        .isEqualTo(1);
    Thread.sleep(1200);
    final UUID workerB = UUID.randomUUID();
    assertThat(
            operationRepository.claimForReconciliation(
                operation.getId(), "tenant-a", DisbursementOperationStep.CREATE_LOAN, workerB, 60))
        .isEqualTo(1);
    final DisbursementOperation reclaimed = load(operation);
    assertThat(reclaimed.getCurrentStep()).isEqualTo(DisbursementOperationStep.CREATE_LOAN);
    assertThat(reclaimed.getOperationState())
        .isEqualTo(DisbursementOperationState.RECOVERY_REQUIRED);
    assertThat(reclaimed.getLeaseMode()).isEqualTo(DisbursementLeaseMode.RECONCILE_ONLY);
    assertThat(reclaimed.getFencingToken()).isEqualTo(3L);

    // The original owner is fenced out after ownership changes.
    assertThat(
            operationRepository.advanceReconciledSuccess(
                operation.getId(),
                "tenant-a",
                workerA,
                1,
                DisbursementOperationStep.CREATE_LOAN,
                null))
        .isZero();
    // Owner, step, lease, and state are current; only this fence is stale.
    assertThat(
            operationRepository.advanceReconciledSuccess(
                operation.getId(),
                "tenant-a",
                workerB,
                2,
                DisbursementOperationStep.CREATE_LOAN,
                null))
        .isZero();
    // Reconciliation cannot turn an uncertain create directly into an executable POST.
    assertThat(
            operationRepository.claimNextExecution(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                UUID.randomUUID(),
                60))
        .isZero();
    assertThat(
            operationRepository.advanceReconciledSuccess(
                operation.getId(),
                "tenant-a",
                workerB,
                3,
                DisbursementOperationStep.CREATE_LOAN,
                781L))
        .isEqualTo(1);
    assertThat(load(operation).getCurrentStep()).isEqualTo(DisbursementOperationStep.APPROVE_LOAN);
  }

  @Test
  void expiredLeaseCannotBeUpdatedAndCallerTimeCannotExtendIt() throws Exception {
    final DisbursementOperation operation = saveOperation(saveApplication("lease-expiry"));
    final UUID owner = UUID.randomUUID();
    assertThat(operationRepository.claimInitialExecution(operation.getId(), "tenant-a", owner, 1))
        .isEqualTo(1);
    assertThat(
            operationRepository.advanceSuccessfulExecutionStep(
                operation.getId(),
                "tenant-a",
                owner,
                1,
                DisbursementOperationStep.VALIDATE_PRODUCT,
                null))
        .isEqualTo(1);
    assertThat(
            operationRepository.claimNextExecution(
                operation.getId(), "tenant-a", DisbursementOperationStep.CREATE_LOAN, owner, 1))
        .isEqualTo(1);
    Thread.sleep(1200);
    assertThat(
            operationRepository.advanceSuccessfulExecutionStep(
                operation.getId(),
                "tenant-a",
                owner,
                2,
                DisbursementOperationStep.CREATE_LOAN,
                null))
        .isZero();
    // The public repository API contains no caller-supplied timestamp capable of bypassing expiry.
    assertThat(
            operationRepository.claimForReconciliation(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                UUID.randomUUID(),
                60))
        .isEqualTo(1);
  }

  @Test
  void attemptStartAndSingleOutcomeAreTenantScopedAndAppendOnly() {
    final DisbursementOperation operation = saveOperation(saveApplication("attempt-integrity"));
    final DisbursementOperationAttempt attempt =
        attemptRepository.saveAndFlush(
            DisbursementOperationAttempt.start(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                1,
                1,
                DisbursementLeaseMode.EXECUTE_STEP));
    eventRepository.saveAndFlush(
        DisbursementOperationAttemptEvent.start(
            attempt, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
    eventRepository.saveAndFlush(
        DisbursementOperationAttemptEvent.outcome(
            attempt,
            DisbursementAttemptState.OUTCOME_UNKNOWN,
            504,
            DisbursementErrorClassification.TIMEOUT,
            "corr-test",
            null,
            null));
    assertThat(eventRepository.findHistory(operation.getId(), "tenant-a")).hasSize(2);
    assertThat(eventRepository.findHistory(operation.getId(), "tenant-b")).isEmpty();

    assertThatThrownBy(
            () ->
                eventRepository.saveAndFlush(
                    DisbursementOperationAttemptEvent.outcome(
                        attempt,
                        DisbursementAttemptState.SUCCEEDED,
                        200,
                        null,
                        "corr-test",
                        77L,
                        null)))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "UPDATE fineract_disbursement_operation_attempt_event SET attempt_state='SUCCEEDED' WHERE attempt_id=?",
                    attempt.getAttemptId()))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "DELETE FROM fineract_disbursement_operation_attempt_event WHERE attempt_id=?",
                    attempt.getAttemptId()))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () -> jdbcTemplate.execute("TRUNCATE fineract_disbursement_operation_attempt_event"))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () -> jdbcTemplate.execute("TRUNCATE fineract_disbursement_operation_attempt"))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void databaseRejectsInvalidStateStepAndMismatchedAttemptEventIdentity() {
    final DisbursementOperation operation = saveOperation(saveApplication("checks"));
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "UPDATE fineract_disbursement_operation SET current_step='DISBURSE_LOAN' WHERE id=?",
                    operation.getId()))
        .isInstanceOf(DataAccessException.class);
    final DisbursementOperationAttempt attempt =
        attemptRepository.saveAndFlush(
            DisbursementOperationAttempt.start(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                1,
                0,
                DisbursementLeaseMode.RECONCILE_ONLY));
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "INSERT INTO fineract_disbursement_operation_attempt_event "
                        + "(event_id,attempt_id,operation_id,tenant_id,step,event_sequence,attempt_state) "
                        + "VALUES (?, ?, ?, ?, ?, 1, 'STARTED')",
                    UUID.randomUUID(),
                    attempt.getAttemptId(),
                    operation.getId(),
                    "tenant-a",
                    "APPROVE_LOAN"))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "INSERT INTO fineract_disbursement_operation_attempt_event "
                        + "(event_id,attempt_id,operation_id,tenant_id,step,event_sequence,attempt_state) "
                        + "VALUES (?, ?, ?, ?, ?, 1, 'STARTED')",
                    UUID.randomUUID(),
                    attempt.getAttemptId(),
                    UUID.randomUUID(),
                    "tenant-a",
                    "CREATE_LOAN"))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void migrationKeepsV10ConstraintAndCreatesTenantCompositeForeignKey() {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_constraint WHERE conname='fk_disbursement_operation_application'",
                Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_constraint WHERE conname='uq_loan_application_tenant_fineract_loan_id'",
                Integer.class))
        .isEqualTo(1);
  }

  @Test
  void v15PersistsOnlySafeStructuredErrorCodesInAttemptOutcome() {
    final DisbursementOperation operation = saveOperation(saveApplication("structured-error"));
    final DisbursementOperationAttempt attempt =
        attemptRepository.saveAndFlush(
            DisbursementOperationAttempt.start(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.CREATE_LOAN,
                1,
                0,
                DisbursementLeaseMode.EXECUTE_STEP));
    eventRepository.saveAndFlush(DisbursementOperationAttemptEvent.start(attempt, "a".repeat(64)));
    eventRepository.saveAndFlush(
        DisbursementOperationAttemptEvent.outcome(
            attempt,
            DisbursementAttemptState.OUTCOME_UNKNOWN,
            403,
            DisbursementErrorClassification.DUPLICATE_EXTERNAL_ID,
            "validation.msg.loan.transaction.externalId.value.must.be.unique",
            null,
            null,
            null));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT upstream_error_code FROM fineract_disbursement_operation_attempt_event "
                    + "WHERE attempt_id = ? AND event_sequence = 2",
                String.class,
                attempt.getAttemptId()))
        .isEqualTo("validation.msg.loan.transaction.externalId.value.must.be.unique");
    assertThatThrownBy(
            () ->
                eventRepository.saveAndFlush(
                    DisbursementOperationAttemptEvent.outcome(
                        attempt,
                        DisbursementAttemptState.OUTCOME_UNKNOWN,
                        403,
                        DisbursementErrorClassification.DUPLICATE_EXTERNAL_ID,
                        "unsafe upstream detail with spaces",
                        null,
                        null,
                        null)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void v12ValidatedTermsSnapshotAndRequestHashPersistTogether() {
    final DisbursementOperation operation = saveOperation(saveApplication("validated-terms"));
    final String snapshot = "{\"principal\":\"100.00\",\"currency\":\"USD\"}";
    final String requestHash = "a".repeat(64);
    final UUID owner = UUID.randomUUID();
    assertThat(operationRepository.claimInitialExecution(operation.getId(), "tenant-a", owner, 60))
        .isEqualTo(1);
    assertThat(
            operationRepository.advanceValidatedProduct(
                operation.getId(), "tenant-a", owner, 1, snapshot, requestHash))
        .isEqualTo(1);

    final var persisted =
        jdbcTemplate.queryForMap(
            "SELECT validated_terms_snapshot, request_sha256 "
                + "FROM fineract_disbursement_operation WHERE id=? AND tenant_id=?",
            operation.getId(),
            "tenant-a");
    assertThat(persisted.get("validated_terms_snapshot")).isEqualTo(snapshot);
    assertThat(persisted.get("request_sha256")).isEqualTo(requestHash);
  }

  private int claimAfter(
      final CountDownLatch start, final DisbursementOperation operation, final UUID owner)
      throws InterruptedException {
    start.await();
    return operationRepository.claimInitialExecution(operation.getId(), "tenant-a", owner, 60);
  }

  private int createAfter(final CountDownLatch start, final LoanApplication application)
      throws InterruptedException {
    start.await();
    try {
      operationRepository.saveAndFlush(operation(application));
      return 1;
    } catch (DataIntegrityViolationException exception) {
      return 0;
    }
  }

  private void expireLease(final DisbursementOperation operation) {
    jdbcTemplate.update(
        "UPDATE fineract_disbursement_operation SET lease_until=clock_timestamp()-INTERVAL '1 second' WHERE id=?",
        operation.getId());
  }

  private void completeOperation(final DisbursementOperation operation) {
    final UUID owner = UUID.randomUUID();
    long fence = 0;
    assertThat(operationRepository.claimInitialExecution(operation.getId(), "tenant-a", owner, 60))
        .isEqualTo(1);
    fence++;
    assertThat(
            operationRepository.advanceSuccessfulExecutionStep(
                operation.getId(),
                "tenant-a",
                owner,
                fence,
                DisbursementOperationStep.VALIDATE_PRODUCT,
                null))
        .isEqualTo(1);
    for (final DisbursementOperationStep step :
        new DisbursementOperationStep[] {
          DisbursementOperationStep.CREATE_LOAN,
          DisbursementOperationStep.APPROVE_LOAN,
          DisbursementOperationStep.DISBURSE_LOAN
        }) {
      assertThat(
              operationRepository.claimNextExecution(
                  operation.getId(), "tenant-a", step, owner, 60))
          .isEqualTo(1);
      fence++;
      assertThat(
              operationRepository.advanceSuccessfulExecutionStep(
                  operation.getId(),
                  "tenant-a",
                  owner,
                  fence,
                  step,
                  step == DisbursementOperationStep.CREATE_LOAN ? 777L : null))
          .isEqualTo(1);
    }
    assertThat(
            operationRepository.claimNextExecution(
                operation.getId(),
                "tenant-a",
                DisbursementOperationStep.VERIFY_DISBURSEMENT,
                owner,
                60))
        .isEqualTo(1);
    fence++;
    assertThat(
            operationRepository.completeAfterVerification(
                operation.getId(), "tenant-a", owner, fence))
        .isEqualTo(1);
  }

  private DisbursementOperation load(final DisbursementOperation operation) {
    return operationRepository.findByIdAndTenantId(operation.getId(), "tenant-a").orElseThrow();
  }

  private LoanApplication saveApplication(final String label) {
    return saveApplication(label, "tenant-a");
  }

  private LoanApplication saveApplication(final String label, final String tenantId) {
    final String ref = label + "-" + UUID.randomUUID().toString().substring(0, 8);
    final LoanApplication application = new LoanApplication();
    application.setApplicationRef(ref);
    application.setStatus(LoanApplicationStatus.APPROVED);
    application.setRequestedAmount(new BigDecimal("100.00"));
    application.setCurrency("USD");
    application.setTenantId(tenantId);
    return loanApplicationRepository.saveAndFlush(application);
  }

  private DisbursementOperation saveOperation(final LoanApplication application) {
    return operationRepository.saveAndFlush(operation(application));
  }

  private UUID insertOperation(
      final LoanApplication application, final String transactionExternalId) {
    final UUID operationId = UUID.randomUUID();
    final String externalReference = "LOS-" + operationId;
    jdbcTemplate.update(
        "INSERT INTO fineract_disbursement_operation "
            + "(id, tenant_id, loan_application_id, application_ref, external_reference, "
            + "disbursement_transaction_external_id, operation_state, current_step, fencing_token, version) "
            + "VALUES (?, ?, ?, ?, ?, ?, 'READY', 'VALIDATE_PRODUCT', 0, 0)",
        operationId,
        application.getTenantId(),
        application.getId(),
        application.getApplicationRef(),
        externalReference,
        transactionExternalId);
    return operationId;
  }

  private static DisbursementOperation operation(final LoanApplication application) {
    return DisbursementOperation.start(
        application.getTenantId(), application.getId(), application.getApplicationRef());
  }
}
