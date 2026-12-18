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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class WebSecurityPropertiesTest {

  @Test
  void localDevelopmentOriginsAndConnectSourcesAreAccepted() {
    final WebSecurityProperties properties =
        properties("http://localhost:4200", "http://localhost:8082");

    properties.validate(false);

    assertThat(SecurityConfig.cspPolicy(properties))
        .contains("connect-src 'self' http://localhost:8082;")
        .contains("frame-ancestors 'none'");
  }

  @Test
  void exactHttpsProductionOriginsAreAcceptedAndUsedForCors() {
    final WebSecurityProperties properties =
        properties("https://los.example.test", "https://api.example.test");
    final var source = new CorsConfig().corsConfigurationSource(properties);
    final var cors =
        source.getCorsConfiguration(new MockHttpServletRequest("GET", "/api/v1/auth/csrf"));

    properties.validate(true);

    assertThat(cors.getAllowedOrigins()).containsExactly("https://los.example.test");
    assertThat(cors.getAllowCredentials()).isTrue();
    assertThat(SecurityConfig.cspPolicy(properties))
        .contains("connect-src 'self' https://api.example.test;");
  }

  @Test
  void wildcardOriginsAreRejectedForCredentialedCors() {
    final WebSecurityProperties properties = properties("*", "https://api.example.test");

    assertThatThrownBy(() -> properties.validate(false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("wildcard");
  }

  @Test
  void originsWithPathsOrUserInfoAreRejected() {
    final WebSecurityProperties withPath =
        properties("https://los.example.test/path", "https://api.example.test");
    final WebSecurityProperties withUserInfo =
        properties("https://user@los.example.test", "https://api.example.test");

    assertThatThrownBy(() -> withPath.validate(true))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("exact HTTP(S) origins");
    assertThatThrownBy(() -> withUserInfo.validate(true))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("exact HTTP(S) origins");
  }

  @Test
  void productionRejectsLocalHttpOriginsAndInsecureCsrfCookies() {
    final WebSecurityProperties localHttp =
        properties("http://localhost:4200", "https://api.example.test");
    final WebSecurityProperties insecureCookie =
        properties("https://los.example.test", "https://api.example.test");
    insecureCookie.setCsrfCookieSecure(false);

    assertThatThrownBy(() -> localHttp.validate(true))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("exact HTTP(S) origins");
    assertThatThrownBy(() -> insecureCookie.validate(true))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Secure CSRF cookies");
  }

  @Test
  void crossSiteCsrfCookieRequiresSecureAttribute() {
    final WebSecurityProperties properties =
        properties("http://localhost:4200", "http://localhost:8082");
    properties.setCsrfCookieSameSite("None");
    properties.setCsrfCookieSecure(false);

    assertThatThrownBy(() -> properties.validate(false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("SameSite=None");
  }

  private static WebSecurityProperties properties(
      final String allowedOrigin, final String connectOrigin) {
    final WebSecurityProperties properties = new WebSecurityProperties();
    properties.setAllowedOrigins(List.of(allowedOrigin));
    properties.setCspConnectOrigins(List.of(connectOrigin));
    properties.setAllowCredentials(true);
    properties.setCsrfCookieSecure(allowedOrigin.startsWith("https://"));
    return properties;
  }
}
