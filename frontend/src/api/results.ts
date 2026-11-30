import { api } from './http';

export interface Replicate {
  no: number;
  raw: string;
  display: string;
  number: number | null;
  qualifier: string | null;
  /** outside the specification's replicate limits */
  oos: boolean;
}

/** One test of a time point: its specification and its result (URS-RES-002/003/004). */
export interface TestResult {
  id: string;
  version: number;
  specTestId: string;
  testName: string;
  format: 'NUMERIC' | 'TEXT';
  unit: string | null;
  replicatesRequired: number;
  decimals: number | null;
  lowerLimit: number | null;
  upperLimit: number | null;
  textLimit: string | null;
  alertLower: number | null;
  alertUpper: number | null;
  status: 'PLANNED' | 'IN_PROGRESS' | 'SUBMITTED' | 'L1_APPROVED' | 'APPROVED' | 'REJECTED' | 'NOT_TESTED' | 'CANCELLED';
  replicates: Replicate[];
  /** the reportable result as shown (rounded to the spec's decimals) */
  reportable: string | null;
  reportableNumeric: number | null;
  /** some replicates were qualified (e.g. <LOQ) and left out of the mean */
  mixed: boolean;
  analystId: string | null;
  analystName: string | null;
  testDate: string | null;
  reference: string | null;
  notTestedReason: string | null;
  submittedAt: string | null;
  /** flags evaluated by the server on every save (URS-RES-005, URS-OOT-002) */
  oos: boolean;
  alert: boolean;
  oot: boolean;
  flagReason: string | null;
  /** the previous time point's result and the % change from it, when there was one */
  ootPrevious: number | null;
  ootChangePct: number | null;
  /** the OOS / OOT investigation the result is linked to (URS-OOT-004) */
  investigationRef: string | null;
  review: Review;
}

export type ReviewStage = 'ENTRY' | 'AWAITING_REVIEW' | 'AWAITING_APPROVAL' | 'APPROVED' | 'REJECTED';

/** Where a result stands in review, and what the reviewer should look at (URS-REV-002). */
export interface Review {
  stage: ReviewStage;
  l1By: string | null;
  l1At: string | null;
  approvedBy: string | null;
  approvedAt: string | null;
  rejectedBy: string | null;
  rejectedAt: string | null;
  rejectedReason: string | null;
  reopenCount: number;
  reopenReason: string | null;
  /** OOS, OOT, ALERT, MIXED, NOT_TESTED, EDITED, REJECTED_BEFORE, REOPENED */
  exceptions: string[];
}

export type Flag = 'OOS' | 'ALERT' | 'OOT';

/** A flagged result on the OOS / OOT list (URS-OOT-001). */
export interface FlaggedResult {
  resultId: string;
  timepointId: string;
  studyId: string;
  studyCode: string;
  siteCode: string;
  productCode: string;
  lotNumber: string;
  conditionLabel: string;
  label: string;
  testName: string;
  reportable: string | null;
  unit: string | null;
  lowerLimit: number | null;
  upperLimit: number | null;
  status: TestResult['status'];
  oos: boolean;
  alert: boolean;
  oot: boolean;
  flagReason: string | null;
  testDate: string | null;
  analystName: string | null;
  investigationRef: string | null;
  submittedAt: string | null;
}

export interface TimepointResults {
  timepointId: string;
  /** what a review signature signs */
  timepointVersion: number;
  studyId: string;
  studyCode: string;
  productCode: string;
  lotNumber: string;
  conditionLabel: string;
  label: string;
  status: string;
  pulledOn: string | null;
  testingStartedOn: string | null;
  testingCompletedOn: string | null;
  siteToday: string;
  referenceRequired: boolean;
  /** in testing, and the user may enter results at the site */
  editable: boolean;
  approvalLevel: 'SINGLE' | 'DOUBLE';
  /** PULLED_EARLY, PULLED_LATE, BACK_ENTRY, TESTING_LATE */
  exceptions: string[];
  /** the user may review (level 1), approve (final) or reopen approved results here */
  canReview: boolean;
  canApprove: boolean;
  canReopen: boolean;
  results: TestResult[];
}

/** A time point waiting for the user's review or approval. */
export interface ReviewItem {
  timepointId: string;
  studyId: string;
  studyCode: string;
  siteCode: string;
  productCode: string;
  lotNumber: string;
  conditionLabel: string;
  label: string;
  nextStep: 'REVIEW' | 'APPROVE';
  awaitingReview: number;
  awaitingApproval: number;
  oos: number;
  oot: number;
  alert: number;
  waitingSince: string | null;
}

export interface Selected {
  resultId: string;
  expectedVersion: number;
}

export const resultKeys = {
  review: ['review-queue'] as const,
  timepoint: (id: string) => ['timepoint-results', id] as const,
  flagged: (flag: Flag | 'ALL') => ['flagged-results', flag] as const,
};

export const resultsApi = {
  timepoint: (timepointId: string) => api<TimepointResults>('GET', `/api/v1/study-timepoints/${timepointId}/results`),
  save: (id: string, input: { expectedVersion: number; replicates: string[]; testDate?: string; reference?: string }) =>
    api<TimepointResults>('PUT', `/api/v1/test-results/${id}`, input),
  submit: (id: string, expectedVersion: number) =>
    api<TimepointResults>('POST', `/api/v1/test-results/${id}/submit`, { expectedVersion }),
  notTested: (id: string, expectedVersion: number, reason: string) =>
    api<TimepointResults>('POST', `/api/v1/test-results/${id}/not-tested`, { expectedVersion, reason }),
  flagged: (flag: Flag | 'ALL') =>
    api<FlaggedResult[]>('GET', `/api/v1/results/flagged${flag === 'ALL' ? '' : `?flag=${flag}`}`),
  reviewQueue: () => api<ReviewItem[]>('GET', '/api/v1/review'),
  review: (timepointId: string, expectedVersion: number, results: Selected[], comment?: string) =>
    api<TimepointResults>('POST', `/api/v1/study-timepoints/${timepointId}/review`, { expectedVersion, results, comment }),
  approve: (timepointId: string, expectedVersion: number, results: Selected[], comment?: string) =>
    api<TimepointResults>('POST', `/api/v1/study-timepoints/${timepointId}/approve-results`, { expectedVersion, results, comment }),
  reject: (timepointId: string, results: Selected[], reason: string) =>
    api<TimepointResults>('POST', `/api/v1/study-timepoints/${timepointId}/reject-results`, { results, reason }),
  reopen: (resultId: string, expectedVersion: number, reason: string) =>
    api<TimepointResults>('POST', `/api/v1/test-results/${resultId}/reopen`, { expectedVersion, reason }),
  linkInvestigation: (id: string, expectedVersion: number, reference: string, reason?: string) =>
    api<TimepointResults>('POST', `/api/v1/test-results/${id}/investigation`, { expectedVersion, reference, reason }),
};
