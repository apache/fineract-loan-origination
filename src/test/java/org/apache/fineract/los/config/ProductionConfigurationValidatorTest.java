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

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.fineract.los.bridge.FineractClientProperties;
import org.apache.fineract.los.security.JwtProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProductionConfigurationValidatorTest {

  @Test
  void testProfileRetainsSafeDevelopmentConfiguration() {
    final MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("test");

    assertThatCode(
            () ->
                new ProductionConfigurationValidator(
                        environment,
                        new FineractClientProperties(),
                        new JwtProperties(),
                        localWebSecurityProperties())
                    .validate())
        .doesNotThrowAnyException();
  }

  @Test
  void productionRequiresExplicitDatabaseAndIdentityValues() {
    final MockEnvironment environment = productionEnvironment(false);

    assertThatThrownBy(
            () ->
                new ProductionConfigurationValidator(
                        environment,
                        validFineractProperties(),
                        strongJwtProperties(),
                        productionWebSecurityProperties())
                    .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("spring.datasource.password");
  }

  @Test
  void productionRejectsHttpFineractUrl() {
    final MockEnvironment environment = productionEnvironment(true);
    final FineractClientProperties fineract = validFineractProperties();
    fineract.setBaseUrl("http://fineract.internal");

    assertThatThrownBy(
            () ->
                new ProductionConfigurationValidator(
                        environment,
                        fineract,
                        strongJwtProperties(),
                        productionWebSecurityProperties())
                    .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("HTTPS");
  }

  @Test
  void productionRejectsBuiltInDevelopmentJwtKey() {
    final MockEnvironment environment = productionEnvironment(true);
    final JwtProperties developmentKey = new JwtProperties();
    developmentKey.setSecret("los-dev-secret-min-32-chars-change-in-prod!!");

    assertThatThrownBy(
            () ->
                new ProductionConfigurationValidator(
                        environment,
                        validFineractProperties(),
                        developmentKey,
                        productionWebSecurityProperties())
                    .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("development JWT");
  }

  @Test
  void productionRejectsPublicSwaggerConfiguration() {
    final MockEnvironment environment = productionEnvironment(true);
    environment.withProperty("springdoc.api-docs.enabled", "true");

    assertThatThrownBy(
            () ->
                new ProductionConfigurationValidator(
                        environment,
                        validFineractProperties(),
                        strongJwtProperties(),
                        productionWebSecurityProperties())
                    .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Swagger and OpenAPI must be disabled");
  }

  private static MockEnvironment productionEnvironment(final boolean includeDatabasePassword) {
    final MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("production");
    environment
        .withProperty("spring.datasource.url", "jdbc:postgresql://db.internal/los")
        .withProperty("spring.datasource.username", "los-service")
        .withProperty("los.fineract.base-url", "https://fineract.internal")
        .withProperty("los.deployment.environment", "production")
        .withProperty("los.fineract.tenant-id", "tenant-a")
        .withProperty("los.fineract.tenant-header-name", "Fineract-Platform-TenantId")
        .withProperty("los.fineract.username", "los-service")
        .withProperty("los.fineract.password", "injected-secret")
        .withProperty("LOS_CORS_ALLOWED_ORIGINS", "https://los.example.test")
        .withProperty("LOS_CSP_CONNECT_ORIGINS", "https://api.example.test")
        .withProperty("LOS_CSRF_COOKIE_SAME_SITE", "Lax")
        .withProperty("LOS_BUSINESS_TIME_ZONE", "America/New_York")
        .withProperty("los.business-time-zone", "America/New_York")
        .withProperty("springdoc.api-docs.enabled", "false")
        .withProperty("springdoc.swagger-ui.enabled", "false");
    if (includeDatabasePassword) {
      environment.withProperty("spring.datasource.password", "injected-secret");
    }
    return environment;
  }

  private static FineractClientProperties validFineractProperties() {
    final FineractClientProperties properties = new FineractClientProperties();
    properties.setBaseUrl("https://fineract.internal");
    properties.setUsername("los-service");
    properties.setPassword("injected-secret");
    properties.setTenantId("tenant-a");
    properties.setTenantHeaderName("Fineract-Platform-TenantId");
    properties.setMockEnabled(false);
    return properties;
  }

  private static JwtProperties strongJwtProperties() {
    final JwtProperties properties = new JwtProperties();
    properties.setSecret("test-only-value-that-is-long-enough-to-pass");
    return properties;
  }

  private static WebSecurityProperties localWebSecurityProperties() {
    final WebSecurityProperties properties = new WebSecurityProperties();
    properties.setAllowedOrigins(java.util.List.of("http://localhost:4200"));
    properties.setCspConnectOrigins(java.util.List.of("http://localhost:8082"));
    properties.setCsrfCookieSecure(false);
    properties.validate(false);
    return properties;
  }

  private static WebSecurityProperties productionWebSecurityProperties() {
    final WebSecurityProperties properties = new WebSecurityProperties();
    properties.setAllowedOrigins(java.util.List.of("https://los.example.test"));
    properties.setCspConnectOrigins(java.util.List.of("https://api.example.test"));
    properties.setAllowCredentials(true);
    properties.setCsrfCookieSecure(true);
    properties.setCsrfCookieSameSite("Lax");
    properties.validate(true);
    return properties;
  }
}
