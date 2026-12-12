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

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Required, redacted configuration for the destructive opt-in real Fineract scenario. */
final class RealFineractTestSettings {

  private final String baseUrl;
  private final String tenantId;
  private final String tenantHeaderName;
  private final long clientId;
  private final long loanProductId;
  private final BigDecimal principal;
  private final String currency;
  private final int tenorMonths;
  private final LocalDate expectedDisbursementDate;
  private final String lostResponseAfter;

  private RealFineractTestSettings(
      final String baseUrl,
      final String tenantId,
      final String tenantHeaderName,
      final long clientId,
      final long loanProductId,
      final BigDecimal principal,
      final String currency,
      final int tenorMonths,
      final LocalDate expectedDisbursementDate,
      final String lostResponseAfter) {
    this.baseUrl = baseUrl;
    this.tenantId = tenantId;
    this.tenantHeaderName = tenantHeaderName;
    this.clientId = clientId;
    this.loanProductId = loanProductId;
    this.principal = principal;
    this.currency = currency;
    this.tenorMonths = tenorMonths;
    this.expectedDisbursementDate = expectedDisbursementDate;
    this.lostResponseAfter = lostResponseAfter;
  }

  static RealFineractTestSettings fromEnvironment(final Map<String, String> environment) {
    final List<String> missing = new ArrayList<>();
    final List<String> invalid = new ArrayList<>();
    final String enabled = required(environment, "LOS_REAL_FINERACT_ENABLED", missing);
    final String isolated =
        required(environment, "LOS_REAL_FINERACT_ISOLATED_NON_PRODUCTION", missing);
    final String baseUrl = required(environment, "LOS_REAL_FINERACT_BASE_URL", missing);
    final String tenantId = required(environment, "LOS_REAL_FINERACT_TENANT_ID", missing);
    final String tenantHeader =
        required(environment, "LOS_REAL_FINERACT_TENANT_HEADER_NAME", missing);
    required(environment, "LOS_REAL_FINERACT_USERNAME", missing);
    required(environment, "LOS_REAL_FINERACT_PASSWORD", missing);
    final long clientId =
        positiveLong(environment, "LOS_REAL_FINERACT_CLIENT_ID", missing, invalid);
    final long productId =
        positiveLong(environment, "LOS_REAL_FINERACT_LOAN_PRODUCT_ID", missing, invalid);
    final BigDecimal principal =
        positiveDecimal(environment, "LOS_REAL_FINERACT_AMOUNT", missing, invalid);
    final String currency = required(environment, "LOS_REAL_FINERACT_CURRENCY", missing);
    final int tenor = positiveInt(environment, "LOS_REAL_FINERACT_TENOR_MONTHS", missing, invalid);
    final LocalDate expectedDate =
        isoDate(environment, "LOS_REAL_FINERACT_EXPECTED_DISBURSEMENT_DATE", missing, invalid);
    final String lostResponseAfter =
        required(environment, "LOS_REAL_FINERACT_LOST_RESPONSE_AFTER", missing);

    if (!missing.isEmpty()) {
      throw new IllegalStateException(
          "Real Fineract Cucumber suite requires these environment variables: "
              + String.join(", ", missing));
    }
    if (!invalid.isEmpty()) {
      throw new IllegalStateException(
          "Real Fineract Cucumber suite has invalid values for: " + String.join(", ", invalid));
    }
    if (!"true".equalsIgnoreCase(enabled)
        || !"true".equalsIgnoreCase(isolated)
        || !tenantHeader.matches("[A-Za-z0-9-]{1,80}")
        || !currency.matches("[A-Z]{3}")
        || !List.of("create", "approve", "disburse").contains(lostResponseAfter)) {
      throw new IllegalStateException(
          "Real Fineract Cucumber suite requires ENABLED=true, explicit isolated non-production "
              + "confirmation, a valid tenant header/currency, and LOST_RESPONSE_AFTER in "
              + "{create,approve,disburse}.");
    }
    validateHttpsBaseUrl(baseUrl);
    return new RealFineractTestSettings(
        baseUrl,
        tenantId,
        tenantHeader,
        clientId,
        productId,
        principal,
        currency,
        tenor,
        expectedDate,
        lostResponseAfter);
  }

  String baseUrl() {
    return baseUrl;
  }

  String tenantId() {
    return tenantId;
  }

  String tenantHeaderName() {
    return tenantHeaderName;
  }

  long clientId() {
    return clientId;
  }

  long loanProductId() {
    return loanProductId;
  }

  BigDecimal principal() {
    return principal;
  }

  String currency() {
    return currency;
  }

  int tenorMonths() {
    return tenorMonths;
  }

  LocalDate expectedDisbursementDate() {
    return expectedDisbursementDate;
  }

  String lostResponseAfter() {
    return lostResponseAfter;
  }

  private static String required(
      final Map<String, String> environment, final String key, final List<String> missing) {
    final String value = environment.get(key);
    if (value == null || value.isBlank()) {
      missing.add(key);
      return "";
    }
    return value.trim();
  }

  private static long positiveLong(
      final Map<String, String> environment,
      final String key,
      final List<String> missing,
      final List<String> invalid) {
    final String value = required(environment, key, missing);
    try {
      final long parsed = Long.parseLong(value);
      if (parsed > 0) {
        return parsed;
      }
    } catch (NumberFormatException ignored) {
      // Report the variable name only; do not include untrusted values in test output.
    }
    if (!missing.contains(key)) {
      invalid.add(key);
    }
    return 0;
  }

  private static int positiveInt(
      final Map<String, String> environment,
      final String key,
      final List<String> missing,
      final List<String> invalid) {
    final long parsed = positiveLong(environment, key, missing, invalid);
    if (parsed > 0 && parsed <= Integer.MAX_VALUE) {
      return (int) parsed;
    }
    if (!missing.contains(key) && !invalid.contains(key)) {
      invalid.add(key);
    }
    return 0;
  }

  private static BigDecimal positiveDecimal(
      final Map<String, String> environment,
      final String key,
      final List<String> missing,
      final List<String> invalid) {
    final String value = required(environment, key, missing);
    try {
      final BigDecimal parsed = new BigDecimal(value);
      if (parsed.signum() > 0) {
        return parsed;
      }
    } catch (NumberFormatException ignored) {
      // Report the variable name only; do not include untrusted values in test output.
    }
    if (!missing.contains(key)) {
      invalid.add(key);
    }
    return BigDecimal.ZERO;
  }

  private static LocalDate isoDate(
      final Map<String, String> environment,
      final String key,
      final List<String> missing,
      final List<String> invalid) {
    final String value = required(environment, key, missing);
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException ignored) {
      if (!missing.contains(key)) {
        invalid.add(key);
      }
      return null;
    }
  }

  private static void validateHttpsBaseUrl(final String value) {
    try {
      final URI uri = URI.create(value);
      if (!"https".equalsIgnoreCase(uri.getScheme())
          || uri.getHost() == null
          || uri.getRawUserInfo() != null
          || uri.getRawQuery() != null
          || uri.getRawFragment() != null) {
        throw new IllegalArgumentException();
      }
    } catch (IllegalArgumentException invalidUrl) {
      throw new IllegalStateException(
          "LOS_REAL_FINERACT_BASE_URL must be HTTPS and must not include embedded credentials, "
              + "query, or fragment.");
    }
  }
}
