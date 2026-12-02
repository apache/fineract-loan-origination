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
import { Component, OnInit, inject, signal } from '@angular/core';
import { Router, RouterOutlet } from '@angular/router';
import { StaffAuthService, StaffProfile } from '../../core/services/staff-auth.service';
import { StaffSidebarComponent } from '../staff-sidebar/staff-sidebar.component';

const SIDEBAR_KEY = 'los-staff-sidebar-collapsed';

@Component({
  selector: 'los-staff-layout',
  standalone: true,
  imports: [RouterOutlet, StaffSidebarComponent],
  templateUrl: './staff-layout.component.html',
  styleUrl: './staff-layout.component.scss',
})
export class StaffLayoutComponent implements OnInit {
  private readonly staffAuth = inject(StaffAuthService);
  private readonly router = inject(Router);

  profile: StaffProfile | null = null;
  readonly collapsed = signal(this.readCollapsed());

  get rolePillClass(): string {
    const role = this.profile?.losRole ?? '';
    if (role.includes('LOAN_OFFICER')) return 'role-pill loan-officer';
    if (role.includes('CREDIT_COMMITTEE')) return 'role-pill credit-committee';
    if (role.includes('BRANCH_MANAGER')) return 'role-pill branch-manager';
    return 'role-pill';
  }

  ngOnInit(): void {
    this.profile = this.staffAuth.getProfile();
  }

  toggleSidebar(): void {
    const next = !this.collapsed();
    this.collapsed.set(next);
    try {
      localStorage.setItem(SIDEBAR_KEY, String(next));
    } catch {
      /* ignore */
    }
  }

  logout(): void {
    this.staffAuth.logout();
    this.router.navigate(['/staff/login']);
  }

  private readCollapsed(): boolean {
    try {
      return localStorage.getItem(SIDEBAR_KEY) === 'true';
    } catch {
      return false;
    }
  }
}
