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
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Exact browser origins and cookie settings used by CORS and the content security policy. */
@Getter
@Setter
@ConfigurationProperties(prefix = "los.web-security")
public class WebSecurityProperties {

  private List<String> allowedOrigins = List.of();
  private List<String> cspConnectOrigins = List.of();
  private boolean allowCredentials = true;
  private boolean csrfCookieSecure = true;
  private String csrfCookieSameSite = "Lax";

  public void validate(final boolean productionLike) {
    validateOrigins(allowedOrigins, "CORS allowed origins", productionLike);
    validateOrigins(cspConnectOrigins, "CSP connect origins", productionLike);
    if (productionLike && !allowCredentials) {
      // The current browser login flow uses a credentialed CSRF cookie. Deployments can turn
      // credentials off only when they also replace that flow with a non-cookie CSRF strategy.
      throw new IllegalStateException(
          "Production requires credentialed CORS for the browser CSRF cookie flow.");
    }
    if (productionLike && !csrfCookieSecure) {
      throw new IllegalStateException("Production requires Secure CSRF cookies.");
    }
    if (!List.of("Strict", "Lax", "None").contains(csrfCookieSameSite)) {
      throw new IllegalStateException("CSRF cookie SameSite must be Strict, Lax, or None.");
    }
    if ("None".equals(csrfCookieSameSite) && !csrfCookieSecure) {
      throw new IllegalStateException("SameSite=None CSRF cookies must also be Secure.");
    }
  }

  private static void validateOrigins(
      final List<String> origins, final String label, final boolean productionLike) {
    if (origins == null || origins.isEmpty()) {
      throw new IllegalStateException(label + " must contain at least one exact origin.");
    }
    for (String configuredOrigin : origins) {
      if (configuredOrigin == null
          || configuredOrigin.isBlank()
          || configuredOrigin.contains("*")) {
        throw new IllegalStateException(label + " must not contain blank or wildcard origins.");
      }
      final URI origin;
      try {
        origin = URI.create(configuredOrigin.trim());
      } catch (IllegalArgumentException invalidOrigin) {
        throw new IllegalStateException(label + " contains an invalid origin.", invalidOrigin);
      }
      final String scheme = origin.getScheme();
      if (origin.getHost() == null
          || !origin.isAbsolute()
          || origin.getRawUserInfo() != null
          || origin.getRawQuery() != null
          || origin.getRawFragment() != null
          || (origin.getRawPath() != null && !origin.getRawPath().isEmpty())
          || !("https".equalsIgnoreCase(scheme)
              || (!productionLike && "http".equalsIgnoreCase(scheme)))) {
        throw new IllegalStateException(
            label + " must contain exact HTTP(S) origins without paths.");
      }
      if (productionLike
          && (origin.getHost().equalsIgnoreCase("localhost")
              || origin.getHost().equals("127.0.0.1")
              || origin.getHost().equals("::1"))) {
        throw new IllegalStateException(label + " must not contain local development origins.");
      }
    }
  }
}
