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
 * distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.fineract.los.bridge;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.fineract.los.domain.DisbursementOperation;
import org.junit.jupiter.api.Test;

class DisbursementOperationIdentityTest {

  @Test
  void startCreatesDistinctStableLoanAndTransactionExternalIds() {
    final DisbursementOperation operation =
        DisbursementOperation.start("tenant-a", 42L, "LOS-2026-00042");

    assertThat(operation.getExternalReference()).isEqualTo("LOS-" + operation.getId());
    assertThat(operation.getDisbursementTransactionExternalId())
        .isEqualTo("LOS-DISB-" + operation.getId())
        .isNotEqualTo(operation.getExternalReference());
  }
}
