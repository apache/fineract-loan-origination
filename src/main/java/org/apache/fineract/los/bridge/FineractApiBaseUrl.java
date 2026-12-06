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
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.fineract.los.bridge;

import java.net.URI;
import java.net.URISyntaxException;

/** Strictly normalizes the configured Fineract origin or canonical API base URL. */
public final class FineractApiBaseUrl {

  public static final String API_PATH = "/fineract-provider/api/v1";

  private FineractApiBaseUrl() {}

  public static String normalize(final String configuredBaseUrl) {
    if (configuredBaseUrl == null || configuredBaseUrl.isBlank()) {
      throw new IllegalArgumentException("Fineract base URL is required");
    }
    try {
      final URI uri = new URI(configuredBaseUrl.trim());
      final String scheme = uri.getScheme();
      if (uri.getHost() == null
          || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
          || uri.getRawUserInfo() != null
          || uri.getRawQuery() != null
          || uri.getRawFragment() != null) {
        throw new IllegalArgumentException(
            "Fineract base URL must be an HTTP(S) origin or API base");
      }
      String path = uri.getPath();
      if (path == null || !path.equals(uri.getRawPath())) {
        throw new IllegalArgumentException("Fineract base URL path must not use encoded segments");
      }
      while (path.endsWith("/") && !path.isEmpty()) {
        path = path.substring(0, path.length() - 1);
      }
      if (!path.isEmpty() && !API_PATH.equals(path)) {
        throw new IllegalArgumentException("Fineract base URL contains a conflicting API path");
      }
      return new URI(scheme.toLowerCase(), null, uri.getHost(), uri.getPort(), API_PATH, null, null)
          .toString();
    } catch (URISyntaxException exception) {
      throw new IllegalArgumentException("Fineract base URL is invalid", exception);
    }
  }
}
