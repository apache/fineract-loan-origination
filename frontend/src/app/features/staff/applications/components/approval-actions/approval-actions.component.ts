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
import { CommonModule } from '@angular/common';
import { Component, EventEmitter, Input, Output } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApprovalDecisionType } from '../../../../../core/models/enums';

@Component({
  selector: 'los-approval-actions',
  standalone: true,
  imports: [CommonModule, FormsModule],
  templateUrl: './approval-actions.component.html',
  styleUrl: './approval-actions.component.scss',
})
export class ApprovalActionsComponent {
  @Input() displayRole = '';
  @Input() currentStage = '';
  @Input() selectedDecision: ApprovalDecisionType | null = null;
  @Input() comments = '';
  @Input() commentsError = false;
  @Input() decisionError: string | null = null;
  @Input() decisionSuccess = false;
  @Input() submitting = false;
  @Output() selectedDecisionChange = new EventEmitter<ApprovalDecisionType | null>();
  @Output() commentsChange = new EventEmitter<string>();
  @Output() decisionSubmit = new EventEmitter<void>();
}
