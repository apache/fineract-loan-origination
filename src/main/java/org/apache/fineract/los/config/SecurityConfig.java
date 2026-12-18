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

import org.apache.fineract.los.bridge.FineractClientProperties;
import org.apache.fineract.los.security.FineractAuthenticationProvider;
import org.apache.fineract.los.security.JwtAuthFilter;
import org.apache.fineract.los.security.JwtService;
import org.apache.fineract.los.security.LosAccessDeniedHandler;
import org.apache.fineract.los.security.TenantBindingFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfigurationSource;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

  private static final RequestMatcher BEARER_TOKEN_REQUEST =
      request -> {
        final String authorization = request.getHeader("Authorization");
        return authorization != null
            && authorization.length() > 7
            && authorization.regionMatches(true, 0, "Bearer ", 0, 7);
      };

  static String cspPolicy(final WebSecurityProperties properties) {
    return "default-src 'self'; "
        + "script-src 'self' 'unsafe-inline'; "
        + "style-src 'self' 'unsafe-inline'; "
        + "img-src 'self' data: https:; "
        + "font-src 'self' data:; "
        + "connect-src 'self' "
        + String.join(" ", properties.getCspConnectOrigins())
        + "; "
        + "object-src 'none'; "
        + "frame-ancestors 'none'; "
        + "base-uri 'self'; "
        + "form-action 'self'";
  }

  /**
   * Customer-facing chain (Order 1). Covers customer endpoints only. Authentication is handled via
   * LOS-issued JWT tokens — credentials are validated locally against the {@code
   * customer_credentials} table; Fineract is never consulted for customer login.
   *
   * <p>Note: `/api/v1/loan-applications/**` is intentionally EXCLUDED here so that staff can access
   * these endpoints via Basic Auth (handled by Order 2 chain).
   */
  @Bean
  @Order(1)
  SecurityFilterChain jwtSecurityFilterChain(
      final HttpSecurity http,
      final JwtService jwtService,
      final FineractClientProperties fineractProperties,
      final LosAccessDeniedHandler accessDeniedHandler,
      final CorsConfigurationSource corsConfigurationSource,
      final WebSecurityProperties webSecurityProperties)
      throws Exception {

    http.securityMatcher("/api/v1/customer/**")
        .cors(cors -> cors.configurationSource(corsConfigurationSource))
        .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("CUSTOMER"))
        .addFilterBefore(new JwtAuthFilter(jwtService), UsernamePasswordAuthenticationFilter.class)
        .addFilterAfter(new TenantBindingFilter(fineractProperties), JwtAuthFilter.class)
        .csrf(csrf -> csrf.ignoringRequestMatchers("/api/v1/customer/**"))
        .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .exceptionHandling(exceptions -> exceptions.accessDeniedHandler(accessDeniedHandler))
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .headers(
            headers ->
                headers
                    // X-Content-Type-Options: nosniff — prevents MIME-sniffing attacks
                    .contentTypeOptions(contentType -> {})
                    // X-Frame-Options: DENY — prevents clickjacking
                    .frameOptions(frame -> frame.deny())
                    // HSTS — only effective when the application is deployed behind HTTPS/TLS
                    .httpStrictTransportSecurity(
                        hsts ->
                            hsts.includeSubDomains(true).maxAgeInSeconds(31536000).preload(true))
                    // Content Security Policy
                    .contentSecurityPolicy(
                        csp -> csp.policyDirectives(cspPolicy(webSecurityProperties)))
                    // Referrer-Policy
                    .referrerPolicy(
                        referrer ->
                            referrer.policy(
                                ReferrerPolicyHeaderWriter.ReferrerPolicy
                                    .STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                    // Permissions-Policy
                    .addHeaderWriter(
                        new StaticHeadersWriter(
                            "Permissions-Policy",
                            "geolocation=(), microphone=(), camera=(), payment=()")));

    return http.build();
  }

  /**
   * Staff (Order 2). Covers all remaining endpoints including admin, approval, disbursement, and
   * actuator routes.
   *
   * <p>Authentication supports both JWT tokens (from staff login) and Basic Auth (delegated to
   * Fineract). JWT tokens are validated locally against the staff_credentials table. Basic Auth
   * credentials are forwarded to Fineract's {@code /api/v1/authentication} endpoint via {@link
   * FineractAuthenticationProvider} for backward compatibility.
   */
  @Bean
  @Order(2)
  SecurityFilterChain staffSecurityFilterChain(
      final HttpSecurity http,
      final FineractAuthenticationProvider fineractAuthenticationProvider,
      final JwtService jwtService,
      final FineractClientProperties fineractProperties,
      final LosAccessDeniedHandler accessDeniedHandler,
      final CorsConfigurationSource corsConfigurationSource,
      final WebSecurityProperties webSecurityProperties)
      throws Exception {

    http.csrf(
            csrf ->
                csrf.csrfTokenRepository(csrfTokenRepository(webSecurityProperties))
                    .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                    .ignoringRequestMatchers(BEARER_TOKEN_REQUEST))
        .cors(cors -> cors.configurationSource(corsConfigurationSource))
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .exceptionHandling(exceptions -> exceptions.accessDeniedHandler(accessDeniedHandler))
        .authenticationProvider(fineractAuthenticationProvider)
        .addFilterBefore(new JwtAuthFilter(jwtService), UsernamePasswordAuthenticationFilter.class)
        .addFilterAfter(
            new TenantBindingFilter(fineractProperties), BasicAuthenticationFilter.class)
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(
                        "/actuator/health",
                        "/actuator/info",
                        "/api/v1/auth/**",
                        "/swagger-ui/**",
                        "/swagger-ui.html",
                        "/v3/api-docs/**")
                    .permitAll()
                    .requestMatchers("/api/v1/loan-applications/**")
                    .hasRole("STAFF")
                    .anyRequest()
                    .hasAnyRole("STAFF", "ADMIN"))
        .httpBasic(basic -> basic.realmName("Fineract Loan Origination Service"))
        .formLogin(AbstractHttpConfigurer::disable)
        .headers(
            headers ->
                headers
                    // X-Content-Type-Options: nosniff
                    .contentTypeOptions(contentType -> {})
                    .frameOptions(frame -> frame.deny())
                    .httpStrictTransportSecurity(
                        hsts ->
                            hsts.includeSubDomains(true).maxAgeInSeconds(31536000).preload(true))
                    .contentSecurityPolicy(
                        csp -> csp.policyDirectives(cspPolicy(webSecurityProperties)))
                    .referrerPolicy(
                        referrer ->
                            referrer.policy(
                                ReferrerPolicyHeaderWriter.ReferrerPolicy
                                    .STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                    .addHeaderWriter(
                        new StaticHeadersWriter(
                            "Permissions-Policy",
                            "geolocation=(), microphone=(), camera=(), payment=()")));

    return http.build();
  }

  private static CookieCsrfTokenRepository csrfTokenRepository(
      final WebSecurityProperties properties) {
    final CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
    repository.setCookiePath("/");
    repository.setCookieCustomizer(
        cookie ->
            cookie
                .secure(properties.isCsrfCookieSecure())
                .sameSite(properties.getCsrfCookieSameSite()));
    return repository;
  }

  /**
   * DelegatingPasswordEncoder with Argon2id as the default for new hashes.
   *
   * <p>Existing BCrypt hashes (prefixed {bcrypt}) continue to verify correctly — no re-hashing or
   * data migration required. New passwords (e.g. via AdminCustomerController) are stored as
   * Argon2id. This is the standard Spring Security migration path when upgrading hash algorithms.
   */
  @Bean
  PasswordEncoder passwordEncoder() {
    final java.util.Map<String, PasswordEncoder> encoders = new java.util.HashMap<>();
    encoders.put("argon2", Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8());
    encoders.put("bcrypt", new BCryptPasswordEncoder());

    final DelegatingPasswordEncoder delegating = new DelegatingPasswordEncoder("argon2", encoders);
    // Hashes already stored without an {id} prefix (raw BCrypt $2a$...) are treated as BCrypt.
    delegating.setDefaultPasswordEncoderForMatches(new BCryptPasswordEncoder());
    return delegating;
  }
}
