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
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { csrfInterceptor } from './csrf.interceptor';

const API_URL = 'http://localhost:8082/api/v1';

describe('csrfInterceptor', () => {
  let http: HttpClient;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([csrfInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpClient);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  it('fetches and attaches a CSRF token for browser-ambient writes', () => {
    http.post(`${API_URL}/auth/staff/login/encrypted`, {}).subscribe();

    const tokenRequest = httpMock.expectOne(`${API_URL}/auth/csrf`);
    expect(tokenRequest.request.method).toBe('GET');
    expect(tokenRequest.request.withCredentials).toBe(true);
    tokenRequest.flush({ headerName: 'X-XSRF-TOKEN', token: 'csrf-test-token' });

    const writeRequest = httpMock.expectOne(`${API_URL}/auth/staff/login/encrypted`);
    expect(writeRequest.request.headers.get('X-XSRF-TOKEN')).toBe('csrf-test-token');
    expect(writeRequest.request.withCredentials).toBe(true);
    writeRequest.flush({});
  });

  it('keeps explicit bearer JWT writes stateless', () => {
    http
      .post(
        `${API_URL}/loan-applications/LOS-2026-00001/disburse`,
        {},
        { headers: { Authorization: 'Bearer signed-jwt' } },
      )
      .subscribe();

    const writeRequest = httpMock.expectOne(`${API_URL}/loan-applications/LOS-2026-00001/disburse`);
    expect(writeRequest.request.headers.has('X-XSRF-TOKEN')).toBe(false);
    expect(writeRequest.request.withCredentials).toBe(false);
    writeRequest.flush({});
  });
});
