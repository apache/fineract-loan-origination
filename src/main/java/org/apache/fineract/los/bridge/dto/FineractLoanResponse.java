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

package org.apache.fineract.los.bridge.dto;

import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Response from Fineract's {@code POST /loans} endpoint.
 *
 * <p>The {@code loanId} is stored on the {@code LoanApplication} entity as {@code fineractLoanId}
 * after successful disbursement, providing a permanent cross-system reference.
 */
@Getter
@Setter
@NoArgsConstructor
public class FineractLoanResponse {

  /**
   * Fineract-assigned loan ID. Stored as fineractLoanId on LoanApplication after successful
   * disbursement.
   */
  private Long loanId;

  /** Fineract resource ID — same as loanId in most cases. */
  private Long resourceId;

  @Builder
  public FineractLoanResponse(final Long loanId, final Long resourceId) {
    this.loanId = loanId;
    this.resourceId = resourceId;
  }
}
