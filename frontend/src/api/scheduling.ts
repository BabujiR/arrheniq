import { api } from './http';
import type { PullCalendar, PullRecordItem, RecordedPull, SiteScheduling } from './types';

export type DateRule = 'LEAVE' | 'MOVE_BEFORE' | 'MOVE_AFTER';

/** GET /api/v1/protocol-versions/{id}/pull-dates (URS-SCH-001/002). */
export interface PullDatePreview {
  algorithm: string;
  protocolVersionId: string;
  siteId: string;
  onStabilityDate: string;
  rules: { saturday: DateRule; sunday: DateRule; holiday: DateRule; holidays: string[] };
  pullDates: {
    label: string;
    value: number;
    unit: 'DAY' | 'WEEK' | 'MONTH';
    calculatedDate: string;
    pullDate: string;
    ruleApplied: string | null;
  }[];
}

export const pullKeys = {
  range: (from: string, to: string) => ['pulls', from, to] as const,
};

export const schedulingApi = {
  /** the pull work list (URS-SCH-005): pulls from..to (at most 93 days) and every overdue pull */
  pulls: (from: string, to: string) => api<PullCalendar>('GET', `/api/v1/pulls?from=${from}&to=${to}`),
  /** records pulls on one date, all or none (URS-INV-002) */
  recordPulls: (input: { pulledOn: string; items: PullRecordItem[]; comment?: string }) =>
    api<RecordedPull[]>('POST', '/api/v1/pulls/record', input),
  settings: () => api<SiteScheduling[]>('GET', '/api/v1/scheduling-settings'),
  updateSettings: (
    siteId: string,
    input: {
      expectedVersion: number;
      saturdayRule: DateRule;
      sundayRule: DateRule;
      holidayRule: DateRule;
      pullWindowDays: number;
      holidays: string[];
      reason: string | null;
    },
  ) => api<SiteScheduling>('PUT', `/api/v1/scheduling-settings/${siteId}`, input),
  pullDates: (protocolVersionId: string, onStabilityDate: string) =>
    api<PullDatePreview>(
      'GET',
      `/api/v1/protocol-versions/${protocolVersionId}/pull-dates?onStabilityDate=${encodeURIComponent(onStabilityDate)}`,
    ),
};
