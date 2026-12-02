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
import { CommonModule } from '@angular/common';
import { ActivatedRoute, Router } from '@angular/router';
import { finalize } from 'rxjs';
import { StaffAuthService } from '../../../core/services/staff-auth.service';
import { StaffLoanApplicationService } from '../../../core/services/staff-loan-application.service';
import { StaffApplicationDetail } from '../../../core/models/staff-application.model';
import { ApprovalDecisionType } from '../../../core/models/enums';
import { ApprovalHistoryComponent } from './components/approval-history/approval-history.component';
import { FineractIntegrationComponent } from './components/fineract-integration/fineract-integration.component';
import { CreditScoreComponent } from './components/credit-score/credit-score.component';
import { ApprovalActionsComponent } from './components/approval-actions/approval-actions.component';

@Component({
  selector: 'los-staff-application-detail',
  standalone: true,
  imports: [
    CommonModule,
    ApprovalHistoryComponent,
    FineractIntegrationComponent,
    CreditScoreComponent,
    ApprovalActionsComponent,
  ],
  templateUrl: './staff-application-detail.component.html',
  styleUrl: './staff-application-detail.component.scss',
})
export class StaffApplicationDetailComponent implements OnInit {
  private readonly staffAuth = inject(StaffAuthService);
  private readonly staffSvc = inject(StaffLoanApplicationService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  readonly loading = signal(true);
  readonly error = signal<string | null>(null);
  readonly startingReview = signal(false);
  readonly reviewError = signal<string | null>(null);
  readonly submitting = signal(false);
  readonly decisionError = signal<string | null>(null);
  readonly decisionSuccess = signal(false);
  readonly commentsError = signal(false);
  readonly selectedDecision = signal<ApprovalDecisionType | null>(null);
  readonly disbursing = signal(false);
  readonly disburseError = signal<string | null>(null);
  readonly disburseSuccess = signal<number | null>(null);

  app: StaffApplicationDetail | null = null;
  comments = '';

  get displayRole(): string {
    return this.staffAuth.getProfile()?.displayRole ?? '';
  }
  get losRole(): string {
    return this.staffAuth.getProfile()?.losRole ?? '';
  }

  /** The stage name this role is responsible for, e.g. LOAN_OFFICER */
  get currentStage(): string {
    return this.losRole.replace('ROLE_', '');
  }

  /** True when the application is UNDER_REVIEW, it is this user's stage, and they haven't decided yet in the current cycle */
  get canDecide(): boolean {
    if (!this.app || this.app.status !== 'UNDER_REVIEW') return false;
    // Check that the application's current stage matches this user's role
    if (this.app.currentApprovalStage && this.app.currentApprovalStage !== this.currentStage) {
      return false;
    }
    const username = this.staffAuth.getProfile()?.username;
    // Block only if officer has a non-REFER decision at the current stage.
    // A REFER decision means they sent it back â€” after resubmission they can decide again.
    const decidedInCurrentCycle = this.app.approvalStages.some(
      (s) =>
        s.decidedBy === username &&
        s.stage === this.currentStage &&
        s.decision != null &&
        s.decision !== 'REFER',
    );
    return !decidedInCurrentCycle;
  }

  triggerDisbursement(): void {
    if (!this.app || this.disbursing()) return;
    this.disbursing.set(true);
    this.disburseError.set(null);
    this.disburseSuccess.set(null);
    this.staffSvc
      .disburse(this.app.applicationRef)
      .pipe(finalize(() => this.disbursing.set(false)))
      .subscribe({
        next: (res) => {
          this.disburseSuccess.set(res.loanId);
          this.loadDetail(this.app!.applicationRef);
        },
        error: (err) => {
          const msg =
            err?.error?.message ??
            err?.message ??
            'Disbursement failed. Please check the Fineract connection and retry.';
          this.disburseError.set(msg);
        },
      });
  }

  ngOnInit(): void {
    const ref = this.route.snapshot.paramMap.get('applicationRef')!;
    this.loadDetail(ref);
  }

  private loadDetail(ref: string): void {
    this.loading.set(true);
    this.staffSvc
      .getDetail(ref)
      .pipe(finalize(() => this.loading.set(false)))
      .subscribe({
        next: (detail) => (this.app = detail),
        error: (err) => this.error.set(err?.message ?? 'Could not load application.'),
      });
  }

  startReview(): void {
    if (!this.app) return;
    this.startingReview.set(true);
    this.reviewError.set(null);
    this.staffSvc
      .startReview(this.app.applicationRef)
      .pipe(finalize(() => this.startingReview.set(false)))
      .subscribe({
        next: () => this.loadDetail(this.app!.applicationRef),
        error: (err) => this.reviewError.set(err?.error?.message ?? 'Could not start review.'),
      });
  }

  submitDecision(): void {
    const decision = this.selectedDecision();
    if (!decision || !this.app) return;

    if (!this.comments.trim()) {
      this.commentsError.set(true);
      return;
    }

    this.commentsError.set(false);
    this.submitting.set(true);
    this.decisionError.set(null);
    this.decisionSuccess.set(false);

    this.staffSvc
      .recordDecision(this.app.applicationRef, { decision, comments: this.comments.trim() })
      .pipe(finalize(() => this.submitting.set(false)))
      .subscribe({
        next: () => {
          this.decisionSuccess.set(true);
          this.comments = '';
          this.selectedDecision.set(null);
          this.loadDetail(this.app!.applicationRef);
        },
        error: (err) => {
          this.decisionError.set(
            err?.error?.message ?? 'Could not record decision. Check the application stage.',
          );
        },
      });
  }

  goBack(): void {
    this.router.navigate(['/staff/applications']);
  }
}
