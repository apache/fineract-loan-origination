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

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.fineract.los.bridge.FineractClientProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class TenantBindingFilterTest {

  private final FineractClientProperties properties = new FineractClientProperties();
  private final TenantBindingFilter filter = new TenantBindingFilter(properties);

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void omittedHeaderUsesAuthenticatedCustomerTenant() throws Exception {
    final CustomerPrincipal principal =
        new CustomerPrincipal("customer-a", null, 41L, "tenant-a", "Customer A");
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities()));
    final MockHttpServletRequest request = new MockHttpServletRequest();
    final MockHttpServletResponse response = new MockHttpServletResponse();
    final MockFilterChain chain = new MockFilterChain();

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(
            ((HttpServletRequest) chain.getRequest()).getHeader(TenantBindingFilter.TENANT_HEADER))
        .isEqualTo("tenant-a");
  }

  @Test
  void spoofedHeaderIsDeniedBeforeControllerRuns() throws Exception {
    final StaffPrincipal principal = new StaffPrincipal("staff-a", "tenant-a", "ROLE_LOAN_OFFICER");
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities()));
    final MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(TenantBindingFilter.TENANT_HEADER, "tenant-b");
    final MockHttpServletResponse response = new MockHttpServletResponse();
    final MockFilterChain chain = new MockFilterChain();

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(chain.getRequest()).isNull();
  }

  @Test
  void basicAuthenticatedIdentityUsesConfiguredFineractTenant() throws Exception {
    properties.setTenantId("configured-tenant");
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                "fineract-user", null, java.util.List.of()));
    final MockHttpServletRequest request = new MockHttpServletRequest();
    final MockHttpServletResponse response = new MockHttpServletResponse();
    final MockFilterChain chain = new MockFilterChain();

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(
            ((HttpServletRequest) chain.getRequest()).getHeader(TenantBindingFilter.TENANT_HEADER))
        .isEqualTo("configured-tenant");
  }
}
