import { api } from './http';

/** A pulled or in-testing time point on the testing work list (URS-RES-001). */
export interface TestingItem {
  timepointId: string;
  version: number;
  studyId: string;
  studyCode: string;
  siteCode: string;
  productCode: string;
  productName: string;
  lotNumber: string;
  conditionLabel: string;
  label: string;
  pulledOn: string;
  status: 'PULLED' | 'IN_TESTING';
  testingStartedOn: string | null;
  testingStartedBy: string | null;
  testsPlanned: number;
  testsEntered: number;
  /** days since the pull (waiting) or since testing started */
  daysWaiting: number;
}

export const testingKeys = { worklist: ['testing'] as const };

export const testingApi = {
  worklist: () => api<TestingItem[]>('GET', '/api/v1/testing'),
  start: (startedOn: string, items: { timepointId: string; expectedVersion: number }[]) =>
    api<TestingItem[]>('POST', '/api/v1/testing/start', { startedOn, items }),
};
