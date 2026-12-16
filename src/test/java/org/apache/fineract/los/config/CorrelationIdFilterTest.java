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

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CorrelationIdFilterTest {

  private final CorrelationIdFilter filter = new CorrelationIdFilter();

  @Test
  void rejectsUntrustedCorrelationValueBeforeEchoingOrLoggingIt() throws Exception {
    final MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(
        CorrelationIdFilter.CORRELATION_ID_HEADER, "bad-id\r\nAuthorization: Basic secret");
    final MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, (servletRequest, servletResponse) -> {});

    final String correlationId = response.getHeader(CorrelationIdFilter.CORRELATION_ID_HEADER);
    assertThat(correlationId).matches("[A-Za-z0-9._:-]{1,100}");
    assertThat(correlationId).isNotEqualTo("bad-id\r\nAuthorization: Basic secret");
  }

  @Test
  void preservesSafeCorrelationValue() throws Exception {
    final MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(CorrelationIdFilter.CORRELATION_ID_HEADER, "support-case-154:attempt.2");
    final MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, (servletRequest, servletResponse) -> {});

    assertThat(response.getHeader(CorrelationIdFilter.CORRELATION_ID_HEADER))
        .isEqualTo("support-case-154:attempt.2");
  }
}
