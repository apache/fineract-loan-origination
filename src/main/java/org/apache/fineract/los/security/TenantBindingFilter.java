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

package org.apache.fineract.los.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.los.bridge.FineractClientProperties;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Binds the tenant header used by legacy controller signatures to authenticated identity. */
@RequiredArgsConstructor
public class TenantBindingFilter extends OncePerRequestFilter {

  static final String TENANT_HEADER = "X-Fineract-Platform-TenantId";

  private final FineractClientProperties fineractProperties;

  @Override
  protected void doFilterInternal(
      final HttpServletRequest request,
      final HttpServletResponse response,
      final FilterChain filterChain)
      throws ServletException, IOException {
    final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null || !authentication.isAuthenticated()) {
      filterChain.doFilter(request, response);
      return;
    }

    final String trustedTenant = tenantFor(authentication);
    final String requestedTenant = request.getHeader(TENANT_HEADER);
    if (trustedTenant == null || trustedTenant.isBlank()) {
      response.sendError(HttpServletResponse.SC_FORBIDDEN, "Tenant identity is unavailable");
      return;
    }
    if (requestedTenant != null && !trustedTenant.equals(requestedTenant)) {
      response.sendError(HttpServletResponse.SC_FORBIDDEN, "Tenant identity does not match");
      return;
    }

    filterChain.doFilter(
        new HttpServletRequestWrapper(request) {
          @Override
          public String getHeader(final String name) {
            if (TENANT_HEADER.equalsIgnoreCase(name)) {
              final String boundTenant = request.getHeader(name);
              return boundTenant != null ? boundTenant : trustedTenant;
            }
            return super.getHeader(name);
          }
        },
        response);
  }

  private String tenantFor(final Authentication authentication) {
    final Object principal = authentication.getPrincipal();
    if (principal instanceof CustomerPrincipal customer) {
      return customer.getTenantId();
    }
    if (principal instanceof StaffPrincipal staff) {
      return staff.getTenantId();
    }
    // Fineract Basic authentication is performed using the configured tenant header. Its
    // successful authentication therefore maps the caller to this single configured tenant.
    if (principal instanceof String) {
      return fineractProperties.getTenantId();
    }
    return null;
  }
}
