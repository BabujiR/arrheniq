import { api } from './http';

export interface Replicate {
  no: number;
  raw: string;
  display: string;
  number: number | null;
  qualifier: string | null;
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
}

export interface TimepointResults {
  timepointId: string;
  studyId: string;
  studyCode: string;
  productCode: string;
  lotNumber: string;
  conditionLabel: string;
  label: string;
  status: string;
  pulledOn: string | null;
  testingStartedOn: string | null;
  siteToday: string;
  referenceRequired: boolean;
  /** in testing, and the user may enter results at the site */
  editable: boolean;
  results: TestResult[];
}

export const resultKeys = { timepoint: (id: string) => ['timepoint-results', id] as const };

export const resultsApi = {
  timepoint: (timepointId: string) => api<TimepointResults>('GET', `/api/v1/study-timepoints/${timepointId}/results`),
  save: (id: string, input: { expectedVersion: number; replicates: string[]; testDate?: string; reference?: string }) =>
    api<TimepointResults>('PUT', `/api/v1/test-results/${id}`, input),
  submit: (id: string, expectedVersion: number) =>
    api<TimepointResults>('POST', `/api/v1/test-results/${id}/submit`, { expectedVersion }),
  notTested: (id: string, expectedVersion: number, reason: string) =>
    api<TimepointResults>('POST', `/api/v1/test-results/${id}/not-tested`, { expectedVersion, reason }),
};
