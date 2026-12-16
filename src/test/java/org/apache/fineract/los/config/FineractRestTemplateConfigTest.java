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

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.fineract.los.bridge.FineractClientProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

class FineractRestTemplateConfigTest {

  @Test
  void authenticationPostDoesNotFollowRedirect() throws Exception {
    final AtomicInteger destinationRequests = new AtomicInteger();
    final HttpServer destination = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    destination.createContext(
        "/redirected",
        exchange -> {
          destinationRequests.incrementAndGet();
          final byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    destination.start();

    final AtomicInteger originRequests = new AtomicInteger();
    final HttpServer origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    origin.createContext(
        "/authentication",
        exchange -> {
          originRequests.incrementAndGet();
          exchange.getRequestBody().readAllBytes();
          exchange
              .getResponseHeaders()
              .add(
                  "Location",
                  "http://127.0.0.1:" + destination.getAddress().getPort() + "/redirected");
          exchange.sendResponseHeaders(302, -1);
          exchange.close();
        });
    origin.start();

    try {
      final FineractClientProperties properties = new FineractClientProperties();
      properties.setConnectTimeoutMs(500);
      properties.setReadTimeoutMs(1000);
      final RestTemplate restTemplate =
          new FineractRestTemplateConfig().fineractRestTemplate(properties);

      final ResponseEntity<String> response =
          restTemplate.postForEntity(
              "http://127.0.0.1:" + origin.getAddress().getPort() + "/authentication",
              Map.of("username", "synthetic-user", "password", "synthetic-password"),
              String.class);

      assertThat(response.getStatusCode().value()).isEqualTo(302);
      assertThat(originRequests.get()).isEqualTo(1);
      assertThat(destinationRequests.get()).isZero();
    } finally {
      origin.stop(0);
      destination.stop(0);
    }
  }
}
