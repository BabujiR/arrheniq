import { api, apiFile } from './http';
import type { AwaitingWitness, DestructionWitness, LabelFormat, LabelOptions, SpecImpact, StudyDetails, StudyInventory, StudyLoginInput, StudySchedule, StudySummary, StudyUpdateInput } from './types';

export const studyKeys = {
  all: ['studies'] as const,
  list: (filter: { q?: string; productId?: string; status?: string }) => ['studies', filter] as const,
  study: (id: string) => ['study', id] as const,
  schedule: (id: string) => ['study-schedule', id] as const,
  inventory: (id: string) => ['study-inventory', id] as const,
  labels: (id: string) => ['study-labels', id] as const,
};

function query(params: Record<string, string | undefined>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value) {
      search.set(key, value);
    }
  }
  const s = search.toString();
  return s ? `?${s}` : '';
}

/** Studies (URS-STU-001/002/004/005) and their schedules (URS-SCH-001/002). */
export const studiesApi = {
  list: (filter: { q?: string; productId?: string; status?: string }) =>
    api<StudySummary[]>('GET', `/api/v1/studies${query({ ...filter, limit: '200' })}`),
  get: (id: string) => api<StudyDetails>('GET', `/api/v1/studies/${id}`),
  login: (input: StudyLoginInput) => api<StudySummary[]>('POST', '/api/v1/studies', input),
  update: (id: string, expectedVersion: number, input: StudyUpdateInput) =>
    api<StudyDetails>('PUT', `/api/v1/studies/${id}`, { expectedVersion, ...input }),
  submit: (id: string, expectedVersion: number) =>
    api<StudyDetails>('POST', `/api/v1/studies/${id}/submit`, { expectedVersion }),
  approve: (id: string, expectedVersion: number, comment?: string) =>
    api<StudyDetails>('POST', `/api/v1/studies/${id}/approve`, { expectedVersion, comment }),
  reject: (id: string, expectedVersion: number, reason: string) =>
    api<StudyDetails>('POST', `/api/v1/studies/${id}/reject`, { expectedVersion, reason }),
  discard: (id: string, expectedVersion: number, reason: string) =>
    api<void>('POST', `/api/v1/studies/${id}/discard`, { expectedVersion, reason }),
  attestBackEntry: (id: string, expectedVersion: number, reason: string) =>
    api<StudyDetails>('POST', `/api/v1/studies/${id}/back-entry`, { expectedVersion, reason }),
  terminate: (id: string, expectedVersion: number, reason: string) =>
    api<StudyDetails>('POST', `/api/v1/studies/${id}/terminate`, { expectedVersion, reason }),
  /** what approving a specification version would affect (URS-MD-005) */
  specImpact: (specVersionId: string) => api<SpecImpact>('GET', `/api/v1/spec-versions/${specVersionId}/impact`),
  schedule: (id: string) => api<StudySchedule>('GET', `/api/v1/studies/${id}/schedule`),
  /** units placed, pulled, destroyed and left, and the ledger behind them (URS-INV-001) */
  inventory: (id: string) => api<StudyInventory>('GET', `/api/v1/studies/${id}/inventory`),
  /** more units for a pulled time point, from the reserve (URS-INV-003) */
  extraPull: (timepointId: string, input: { units: number; pulledOn: string; comment: string }) =>
    api<StudyInventory>('POST', `/api/v1/study-timepoints/${timepointId}/extra-pull`, input),
  /** undoes one pull, extra pull or destruction with a reversal entry (URS-INV-005) */
  reverseEntry: (entryId: string, reason: string) =>
    api<StudyInventory>('POST', `/api/v1/inventory-entries/${entryId}/reverse`, { reason }),
  /** who can witness a destruction of this study (URS-INV-006) */
  destructionWitnesses: (studyId: string) =>
    api<DestructionWitness[]>('GET', `/api/v1/studies/${studyId}/destruction-witnesses`),
  /** records a destruction, e-signed by the current user (after re-authentication for the study) */
  destroy: (
    studyId: string,
    input: { expectedVersion: number; units: number; destroyedOn: string; method: string; witnessUserId: string; comment?: string },
  ) => api<StudyInventory>('POST', `/api/v1/studies/${studyId}/destroy`, input),
  /** the named witness signs the destruction (after re-authentication for the entry) */
  witnessDestruction: (entryId: string) => api<StudyInventory>('POST', `/api/v1/inventory-entries/${entryId}/witness`, {}),
  /** templates, time points with printed counts, and the print log */
  labels: (studyId: string) => api<LabelOptions>('GET', `/api/v1/studies/${studyId}/labels`),
  /** prints labels; answers the PDF or ZPL file */
  printLabels: (
    studyId: string,
    input: { templateCode: string; format: LabelFormat; items: { seq: number; copies: number }[]; reason?: string },
  ) => apiFile(`/api/v1/studies/${studyId}/labels/print`, input),
  awaitingMyWitness: () => api<AwaitingWitness[]>('GET', '/api/v1/destructions/awaiting-my-witness'),
  addTimepoint: (
    studyId: string,
    input: { value: number; unit: string; label?: string; unitsPlanned: number; reason: string },
  ) => api<StudySchedule>('POST', `/api/v1/studies/${studyId}/timepoints`, input),
  changePullDate: (timepointId: string, expectedVersion: number, pullDate: string, reason: string) =>
    api<StudySchedule>('PUT', `/api/v1/study-timepoints/${timepointId}/pull-date`, { expectedVersion, pullDate, reason }),
  cancelTimepoint: (timepointId: string, expectedVersion: number, reason: string) =>
    api<StudySchedule>('POST', `/api/v1/study-timepoints/${timepointId}/cancel`, { expectedVersion, reason }),
};
