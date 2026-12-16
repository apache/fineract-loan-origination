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

package org.apache.fineract.los.cucumber.realfineract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RealFineractTestSettingsTest {

  @Test
  void missingConfigurationFailsWithVariableNamesWithoutEchoingSecretValues() {
    final Map<String, String> environment = new HashMap<>();
    environment.put("LOS_REAL_FINERACT_PASSWORD", "synthetic-secret-value");

    assertThatThrownBy(() -> RealFineractTestSettings.fromEnvironment(environment))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("LOS_REAL_FINERACT_ENABLED")
        .hasMessageContaining("LOS_REAL_FINERACT_BASE_URL")
        .hasMessageNotContaining("synthetic-secret-value");
  }

  @Test
  void acceptsOnlyExplicitHttpsIsolatedTenantConfiguration() {
    final Map<String, String> environment = new HashMap<>();
    environment.put("LOS_REAL_FINERACT_ENABLED", "true");
    environment.put("LOS_REAL_FINERACT_ISOLATED_NON_PRODUCTION", "true");
    environment.put("LOS_REAL_FINERACT_BASE_URL", "https://fineract.example.test");
    environment.put("LOS_REAL_FINERACT_TENANT_ID", "disposable-tenant");
    environment.put("LOS_REAL_FINERACT_TENANT_HEADER_NAME", "Fineract-Platform-TenantId");
    environment.put("LOS_REAL_FINERACT_USERNAME", "dedicated-test-user");
    environment.put("LOS_REAL_FINERACT_PASSWORD", "synthetic-secret-value");
    environment.put("LOS_REAL_FINERACT_CLIENT_ID", "5");
    environment.put("LOS_REAL_FINERACT_LOAN_PRODUCT_ID", "7");
    environment.put("LOS_REAL_FINERACT_AMOUNT", "100.00");
    environment.put("LOS_REAL_FINERACT_CURRENCY", "USD");
    environment.put("LOS_REAL_FINERACT_TENOR_MONTHS", "12");
    environment.put("LOS_REAL_FINERACT_EXPECTED_DISBURSEMENT_DATE", "2027-01-15");
    environment.put("LOS_REAL_FINERACT_LOST_RESPONSE_AFTER", "disburse");

    final RealFineractTestSettings settings = RealFineractTestSettings.fromEnvironment(environment);

    assertThat(settings.tenantId()).isEqualTo("disposable-tenant");
    assertThat(settings.expectedDisbursementDate().toString()).isEqualTo("2027-01-15");
  }

  @Test
  void rejectsHttpBaseUrlEvenWithWriteOptIn() {
    final Map<String, String> environment = validEnvironment();
    environment.put("LOS_REAL_FINERACT_BASE_URL", "http://fineract.example.test");

    assertThatThrownBy(() -> RealFineractTestSettings.fromEnvironment(environment))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("must be HTTPS");
  }

  private static Map<String, String> validEnvironment() {
    final Map<String, String> environment = new HashMap<>();
    environment.put("LOS_REAL_FINERACT_ENABLED", "true");
    environment.put("LOS_REAL_FINERACT_ISOLATED_NON_PRODUCTION", "true");
    environment.put("LOS_REAL_FINERACT_BASE_URL", "https://fineract.example.test");
    environment.put("LOS_REAL_FINERACT_TENANT_ID", "disposable-tenant");
    environment.put("LOS_REAL_FINERACT_TENANT_HEADER_NAME", "Fineract-Platform-TenantId");
    environment.put("LOS_REAL_FINERACT_USERNAME", "dedicated-test-user");
    environment.put("LOS_REAL_FINERACT_PASSWORD", "synthetic-secret-value");
    environment.put("LOS_REAL_FINERACT_CLIENT_ID", "5");
    environment.put("LOS_REAL_FINERACT_LOAN_PRODUCT_ID", "7");
    environment.put("LOS_REAL_FINERACT_AMOUNT", "100.00");
    environment.put("LOS_REAL_FINERACT_CURRENCY", "USD");
    environment.put("LOS_REAL_FINERACT_TENOR_MONTHS", "12");
    environment.put("LOS_REAL_FINERACT_EXPECTED_DISBURSEMENT_DATE", "2027-01-15");
    environment.put("LOS_REAL_FINERACT_LOST_RESPONSE_AFTER", "disburse");
    return environment;
  }
}
