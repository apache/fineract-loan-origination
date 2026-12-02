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
import { Component, Input } from '@angular/core';
import { StaffApprovalStage } from '../../../../../core/models/staff-application.model';

@Component({
  selector: 'los-approval-history',
  standalone: true,
  imports: [CommonModule],
  templateUrl: './approval-history.component.html',
  styleUrl: './approval-history.component.scss',
})
export class ApprovalHistoryComponent {
  @Input({ required: true }) stages: StaffApprovalStage[] = [];

  stageName(stage: string): string {
    return stage.replace(/_/g, ' ').replace(/\b\w/g, (character) => character.toUpperCase());
  }
}
