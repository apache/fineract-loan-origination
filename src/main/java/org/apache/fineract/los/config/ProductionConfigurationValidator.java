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

package org.apache.fineract.los.config;

import java.net.URI;
import java.time.ZoneId;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.los.bridge.FineractClientProperties;
import org.apache.fineract.los.security.JwtProperties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Rejects production startup when secrets or identity mapping are absent or unsafe. */
@Component
@RequiredArgsConstructor
public class ProductionConfigurationValidator {

  private final Environment environment;
  private final FineractClientProperties fineract;
  private final JwtProperties jwt;
  private final WebSecurityProperties webSecurity;

  @jakarta.annotation.PostConstruct
  public void validate() {
    final String[] profiles = environment.getActiveProfiles();
    final boolean development =
        Arrays.stream(profiles)
            .anyMatch(profile -> profile.equals("dev") || profile.equals("test"));
    final boolean productionLike =
        Arrays.stream(profiles)
            .anyMatch(
                profile ->
                    profile.equals("production")
                        || profile.equals("prod")
                        || profile.equals("staging"));
    if (development && productionLike) {
      throw new IllegalStateException(
          "Development/test and production profiles cannot be combined.");
    }
    if (!development && !productionLike) {
      throw new IllegalStateException(
          "Activate the dev or test profile, or provide an explicit production/prod/staging profile.");
    }
    if (development) {
      webSecurity.validate(false);
      validateBusinessTimeZone();
      return;
    }
    for (String key :
        new String[] {
          "spring.datasource.url",
          "spring.datasource.username",
          "spring.datasource.password",
          "los.deployment.environment",
          "los.fineract.base-url",
          "los.fineract.tenant-id",
          "los.fineract.tenant-header-name",
          "los.fineract.username",
          "los.fineract.password",
          "LOS_CORS_ALLOWED_ORIGINS",
          "LOS_CSP_CONNECT_ORIGINS",
          "LOS_CSRF_COOKIE_SAME_SITE",
          "LOS_BUSINESS_TIME_ZONE"
        }) {
      if (!StringUtils.hasText(environment.getProperty(key))) {
        throw new IllegalStateException("Missing required production configuration: " + key);
      }
    }
    webSecurity.validate(true);
    validateBusinessTimeZone();
    if (!StringUtils.hasText(jwt.getSecret()) || jwt.getSecret().length() < 32) {
      throw new IllegalStateException(
          "Production requires a JWT signing secret of at least 32 characters.");
    }
    if ("los-dev-secret-min-32-chars-change-in-prod!!".equals(jwt.getSecret())) {
      throw new IllegalStateException(
          "Production cannot use the built-in development JWT signing key.");
    }
    if ("password".equalsIgnoreCase(fineract.getPassword())) {
      throw new IllegalStateException("Production requires explicit Fineract service credentials.");
    }
    final URI baseUri = URI.create(fineract.getBaseUrl());
    if (!"https".equalsIgnoreCase(baseUri.getScheme())
        || !StringUtils.hasText(baseUri.getHost())
        || "localhost".equalsIgnoreCase(baseUri.getHost())
        || "127.0.0.1".equals(baseUri.getHost())) {
      throw new IllegalStateException("Production requires a non-local HTTPS Fineract API URL.");
    }
    if (fineract.isMockEnabled()) {
      throw new IllegalStateException(
          "The Fineract mock adapter cannot be enabled outside dev/test.");
    }
    if (Boolean.parseBoolean(environment.getProperty("springdoc.api-docs.enabled", "false"))
        || Boolean.parseBoolean(environment.getProperty("springdoc.swagger-ui.enabled", "false"))) {
      throw new IllegalStateException(
          "Swagger and OpenAPI must be disabled in production-like profiles.");
    }
  }

  private void validateBusinessTimeZone() {
    try {
      ZoneId.of(environment.getProperty("los.business-time-zone", "UTC"));
    } catch (RuntimeException invalidZone) {
      throw new IllegalStateException("LOS business time zone must be a valid IANA zone ID.");
    }
  }
}
