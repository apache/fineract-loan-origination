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

package org.apache.fineract.los.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.fineract.los.domain.DisbursementOperation;
import org.apache.fineract.los.domain.enums.DisbursementOperationState;
import org.apache.fineract.los.domain.enums.DisbursementOperationStep;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.RepositoryDefinition;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Tenant-scoped persistence and narrowly defined state transitions for disbursement operations. */
@RepositoryDefinition(domainClass = DisbursementOperation.class, idClass = UUID.class)
public interface DisbursementOperationRepository {

  <S extends DisbursementOperation> S save(S operation);

  <S extends DisbursementOperation> S saveAndFlush(S operation);

  void flush();

  @Modifying
  @Transactional
  @Query(
      value =
          "INSERT INTO fineract_disbursement_operation "
              + "(id, tenant_id, loan_application_id, application_ref, external_reference, "
              + "disbursement_transaction_external_id, operation_state, current_step, fencing_token, version) "
              + "VALUES (:id, :tenantId, :applicationId, :applicationRef, :externalReference, "
              + ":disbursementTransactionExternalId, "
              + "'READY', 'VALIDATE_PRODUCT', 0, 0) "
              + "ON CONFLICT (tenant_id, loan_application_id) DO NOTHING",
      nativeQuery = true)
  int insertIfAbsent(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("applicationId") Long applicationId,
      @Param("applicationRef") String applicationRef,
      @Param("externalReference") String externalReference,
      @Param("disbursementTransactionExternalId") String disbursementTransactionExternalId);

  Optional<DisbursementOperation> findByIdAndTenantId(UUID id, String tenantId);

  Optional<DisbursementOperation> findByLoanApplicationIdAndTenantId(
      Long loanApplicationId, String tenantId);

  List<DisbursementOperation> findAllByOperationStateAndTenantId(
      DisbursementOperationState operationState, String tenantId);

  @Query(
      value =
          "SELECT EXISTS (SELECT 1 FROM fineract_disbursement_operation "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state = :state AND lease_mode = :leaseMode "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() "
              + "AND current_step = :#{#step.name()})",
      nativeQuery = true)
  boolean hasCurrentLease(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("state") String state,
      @Param("leaseMode") String leaseMode,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("step") DisbursementOperationStep step);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation SET current_step = 'CREATE_LOAN', "
              + "validated_terms_snapshot = :snapshot, request_sha256 = :requestHash, "
              + "lease_owner = NULL, lease_until = NULL, lease_mode = NULL, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId AND operation_state = 'IN_PROGRESS' "
              + "AND current_step = 'VALIDATE_PRODUCT' AND lease_mode = 'EXECUTE_STEP' "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() AND :requestHash ~ '^[a-f0-9]{64}$'",
      nativeQuery = true)
  int advanceValidatedProduct(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("snapshot") String snapshot,
      @Param("requestHash") String requestHash);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation SET operation_state = 'IN_PROGRESS', "
              + "current_step = 'CREATE_LOAN', validated_terms_snapshot = :snapshot, "
              + "request_sha256 = :requestHash, lease_owner = NULL, lease_until = NULL, lease_mode = NULL, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId AND operation_state = 'RECOVERY_REQUIRED' "
              + "AND current_step = 'VALIDATE_PRODUCT' AND lease_mode = 'RECONCILE_ONLY' "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() AND :requestHash ~ '^[a-f0-9]{64}$'",
      nativeQuery = true)
  int advanceReconciledValidation(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("snapshot") String snapshot,
      @Param("requestHash") String requestHash);

  /** Moves a live execution lease to immediately reclaimable read-only recovery. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation SET operation_state = 'RECOVERY_REQUIRED', "
              + "lease_mode = 'RECONCILE_ONLY', lease_until = clock_timestamp() - INTERVAL '1 millisecond', "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId AND operation_state = 'IN_PROGRESS' "
              + "AND lease_mode = 'EXECUTE_STEP' AND lease_owner = :owner "
              + "AND fencing_token = :fencingToken AND current_step = :#{#step.name()} "
              + "AND lease_until > clock_timestamp()",
      nativeQuery = true)
  int releaseForReconciliation(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("step") DisbursementOperationStep step);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation SET lease_until = "
              + "clock_timestamp() - INTERVAL '1 millisecond', "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state = 'RECOVERY_REQUIRED' AND lease_mode = 'RECONCILE_ONLY' "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND current_step = :#{#step.name()} AND lease_until > clock_timestamp()",
      nativeQuery = true)
  int releaseReconciliationLeaseForRetry(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("step") DisbursementOperationStep step);

  /** Routes definitive configuration/authentication issues to the terminal operator queue. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation SET operation_state = 'RECOVERY_REQUIRED', "
              + "fineract_loan_id = COALESCE(:loanId, fineract_loan_id), "
              + "lease_mode = 'RECONCILE_ONLY', lease_until = clock_timestamp() + INTERVAL '5 seconds', "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId AND operation_state = 'IN_PROGRESS' "
              + "AND lease_mode = 'EXECUTE_STEP' AND lease_owner = :owner "
              + "AND fencing_token = :fencingToken AND current_step = :#{#step.name()} "
              + "AND lease_until > clock_timestamp()",
      nativeQuery = true)
  int moveExecutionToRecoveryForOperator(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("step") DisbursementOperationStep step,
      @Param("loanId") Long loanId);

  /** Claims a newly-created operation for its initial validation step. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET operation_state = 'IN_PROGRESS', lease_owner = :owner, "
              + "lease_until = clock_timestamp() + (:leaseSeconds * INTERVAL '1 second'), "
              + "lease_mode = 'EXECUTE_STEP', fencing_token = fencing_token + 1, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state = 'READY' AND current_step = 'VALIDATE_PRODUCT' "
              + "AND lease_owner IS NULL AND lease_until IS NULL AND lease_mode IS NULL "
              + "AND :owner IS NOT NULL AND :leaseSeconds > 0",
      nativeQuery = true)
  int claimInitialExecution(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("leaseSeconds") int leaseSeconds);

  /**
   * Claims only a persisted next step with no outstanding lease. RECOVERY_REQUIRED, operator
   * action, failed, and terminal states are deliberately excluded by the SQL allowlist.
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET lease_owner = :owner, "
              + "lease_until = clock_timestamp() + (:leaseSeconds * INTERVAL '1 second'), "
              + "lease_mode = 'EXECUTE_STEP', fencing_token = fencing_token + 1, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state = 'IN_PROGRESS' "
              + "AND current_step = :#{#expectedStep.name()} "
              + "AND current_step IN ('CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN', "
              + "'VERIFY_DISBURSEMENT') "
              + "AND lease_owner IS NULL AND lease_until IS NULL AND lease_mode IS NULL "
              + "AND :owner IS NOT NULL AND :leaseSeconds > 0",
      nativeQuery = true)
  int claimNextExecution(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("expectedStep") DisbursementOperationStep expectedStep,
      @Param("owner") UUID owner,
      @Param("leaseSeconds") int leaseSeconds);

  /**
   * Acquires an expired execution/reconciliation lease for read-only reconciliation. A worker may
   * not reclaim its own expired lease; a distinct owner and a new fencing token are required.
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET operation_state = 'RECOVERY_REQUIRED', lease_owner = :owner, "
              + "lease_until = clock_timestamp() + (:leaseSeconds * INTERVAL '1 second'), "
              + "lease_mode = 'RECONCILE_ONLY', fencing_token = fencing_token + 1, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state IN ('IN_PROGRESS', 'RECOVERY_REQUIRED') "
              + "AND current_step = :#{#expectedStep.name()} "
              + "AND lease_owner IS NOT NULL AND lease_until IS NOT NULL "
              + "AND lease_until <= clock_timestamp() "
              + "AND lease_mode IN ('EXECUTE_STEP', 'RECONCILE_ONLY') "
              + "AND lease_owner <> :owner AND :owner IS NOT NULL AND :leaseSeconds > 0",
      nativeQuery = true)
  int claimForReconciliation(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("expectedStep") DisbursementOperationStep expectedStep,
      @Param("owner") UUID owner,
      @Param("leaseSeconds") int leaseSeconds);

  /** Assigns a missing transaction identity only while a fenced pre-disbursement lease is live. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET disbursement_transaction_external_id = 'LOS-DISB-' || id::text, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND disbursement_transaction_external_id IS NULL "
              + "AND ((operation_state = 'RECOVERY_REQUIRED' AND lease_mode = 'RECONCILE_ONLY') "
              + "OR (operation_state = 'IN_PROGRESS' AND lease_mode = 'EXECUTE_STEP')) "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() "
              + "AND current_step = :#{#expectedStep.name()} "
              + "AND current_step IN ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN')",
      nativeQuery = true)
  int assignLegacyTransactionExternalId(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("expectedStep") DisbursementOperationStep expectedStep);

  /** Renews an execution lease only while the exact fenced owner still holds a live lease. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation SET lease_until = "
              + "clock_timestamp() + (:leaseSeconds * INTERVAL '1 second'), "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId AND operation_state = 'IN_PROGRESS' "
              + "AND lease_mode = 'EXECUTE_STEP' AND lease_owner = :owner "
              + "AND fencing_token = :fencingToken AND lease_until > clock_timestamp() "
              + "AND :leaseSeconds > 0",
      nativeQuery = true)
  int renewExecutionLease(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("leaseSeconds") int leaseSeconds);

  /** Reconciliation lease renewal cannot change the step or authorize financial execution. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation SET lease_until = "
              + "clock_timestamp() + (:leaseSeconds * INTERVAL '1 second'), "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId AND operation_state = 'RECOVERY_REQUIRED' "
              + "AND lease_mode = 'RECONCILE_ONLY' AND lease_owner = :owner "
              + "AND fencing_token = :fencingToken AND lease_until > clock_timestamp() "
              + "AND :leaseSeconds > 0",
      nativeQuery = true)
  int renewReconciliationLease(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("leaseSeconds") int leaseSeconds);

  /** Advances exactly one successful non-terminal execution step. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET current_step = CASE current_step "
              + "WHEN 'VALIDATE_PRODUCT' THEN 'CREATE_LOAN' "
              + "WHEN 'CREATE_LOAN' THEN 'APPROVE_LOAN' "
              + "WHEN 'APPROVE_LOAN' THEN 'DISBURSE_LOAN' "
              + "WHEN 'DISBURSE_LOAN' THEN 'VERIFY_DISBURSEMENT' END, "
              + "fineract_loan_id = COALESCE(:fineractLoanId, fineract_loan_id), "
              + "lease_owner = NULL, lease_until = NULL, lease_mode = NULL, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state = 'IN_PROGRESS' AND lease_mode = 'EXECUTE_STEP' "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() AND current_step = :#{#expectedStep.name()} "
              + "AND current_step IN ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN', "
              + "'DISBURSE_LOAN')",
      nativeQuery = true)
  int advanceSuccessfulExecutionStep(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("expectedStep") DisbursementOperationStep expectedStep,
      @Param("fineractLoanId") Long fineractLoanId);

  /** Advances one recovered remote-success step; this method cannot authorize a financial POST. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET operation_state = 'IN_PROGRESS', current_step = CASE current_step "
              + "WHEN 'VALIDATE_PRODUCT' THEN 'CREATE_LOAN' "
              + "WHEN 'CREATE_LOAN' THEN 'APPROVE_LOAN' "
              + "WHEN 'APPROVE_LOAN' THEN 'DISBURSE_LOAN' "
              + "WHEN 'DISBURSE_LOAN' THEN 'VERIFY_DISBURSEMENT' END, "
              + "fineract_loan_id = COALESCE(:fineractLoanId, fineract_loan_id), "
              + "lease_owner = NULL, lease_until = NULL, lease_mode = NULL, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state = 'RECOVERY_REQUIRED' AND lease_mode = 'RECONCILE_ONLY' "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() AND current_step = :#{#expectedStep.name()} "
              + "AND current_step IN ('VALIDATE_PRODUCT', 'CREATE_LOAN', 'APPROVE_LOAN', 'DISBURSE_LOAN')",
      nativeQuery = true)
  int advanceReconciledSuccess(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("expectedStep") DisbursementOperationStep expectedStep,
      @Param("fineractLoanId") Long fineractLoanId);

  /** Completes only the final verification step; no earlier step can be marked completed. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET operation_state = 'COMPLETED', completed_at = clock_timestamp(), "
              + "lease_owner = NULL, lease_until = NULL, lease_mode = NULL, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state IN ('IN_PROGRESS', 'RECOVERY_REQUIRED') "
              + "AND current_step = 'VERIFY_DISBURSEMENT' "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() "
              + "AND lease_mode IN ('EXECUTE_STEP', 'RECONCILE_ONLY') "
              + "AND ((operation_state = 'IN_PROGRESS' AND lease_mode = 'EXECUTE_STEP') "
              + "OR (operation_state = 'RECOVERY_REQUIRED' AND lease_mode = 'RECONCILE_ONLY'))",
      nativeQuery = true)
  int completeAfterVerification(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken);

  /** Marks a definitively failed execution; uncertain/reconciliation work cannot use this path. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET operation_state = 'FAILED', lease_owner = NULL, lease_until = NULL, "
              + "lease_mode = NULL, version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state = 'IN_PROGRESS' AND lease_mode = 'EXECUTE_STEP' "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() AND current_step = :#{#expectedStep.name()}",
      nativeQuery = true)
  int failDefinitively(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("expectedStep") DisbursementOperationStep expectedStep);

  /** Stops automation when reconciliation cannot prove a safe next action. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional
  @Query(
      value =
          "UPDATE fineract_disbursement_operation "
              + "SET operation_state = 'OPERATOR_ACTION_REQUIRED', "
              + "operator_action_required_at = clock_timestamp(), "
              + "lease_owner = NULL, lease_until = NULL, lease_mode = NULL, "
              + "version = version + 1, updated_at = clock_timestamp() "
              + "WHERE id = :id AND tenant_id = :tenantId "
              + "AND operation_state = 'RECOVERY_REQUIRED' AND lease_mode = 'RECONCILE_ONLY' "
              + "AND lease_owner = :owner AND fencing_token = :fencingToken "
              + "AND lease_until > clock_timestamp() AND current_step = :#{#expectedStep.name()}",
      nativeQuery = true)
  int requireOperatorAction(
      @Param("id") UUID id,
      @Param("tenantId") String tenantId,
      @Param("owner") UUID owner,
      @Param("fencingToken") long fencingToken,
      @Param("expectedStep") DisbursementOperationStep expectedStep);
}
