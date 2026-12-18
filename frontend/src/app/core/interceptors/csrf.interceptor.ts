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
import { HttpClient, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { switchMap } from 'rxjs';
import { environment } from '../../../environments/environment';

interface CsrfTokenResponse {
  headerName: string;
  token: string;
}

let csrfToken: CsrfTokenResponse | null = null;

const SAFE_METHODS = new Set(['GET', 'HEAD', 'OPTIONS', 'TRACE']);

/** Adds a CSRF token to browser-ambient writes; bearer JWT requests remain stateless. */
export const csrfInterceptor: HttpInterceptorFn = (req, next) => {
  if (SAFE_METHODS.has(req.method.toUpperCase()) || isBearerRequest(req)) {
    return next(req);
  }

  if (csrfToken) {
    return next(withCsrfToken(req, csrfToken));
  }

  const http = inject(HttpClient);
  return http
    .get<CsrfTokenResponse>(`${environment.losApiUrl}/auth/csrf`, { withCredentials: true })
    .pipe(
      switchMap((response) => {
        csrfToken = response;
        return next(withCsrfToken(req, response));
      }),
    );
};

function isBearerRequest(req: Parameters<HttpInterceptorFn>[0]): boolean {
  return /^Bearer\s+\S+/i.test(req.headers.get('Authorization') ?? '');
}

function withCsrfToken(
  req: Parameters<HttpInterceptorFn>[0],
  response: CsrfTokenResponse,
): Parameters<HttpInterceptorFn>[0] {
  return req.clone({
    withCredentials: true,
    setHeaders: { [response.headerName]: response.token },
  });
}
