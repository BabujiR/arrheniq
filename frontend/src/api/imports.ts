import { api, apiFile } from './http';

/** A row of an import preview: what it will save, or why it is rejected (URS-RES-007). */
export interface PreviewRow {
  line: number;
  study: string;
  timepoint: string;
  testCode: string;
  testName: string | null;
  resultId: string | null;
  timepointId: string | null;
  version: number | null;
  replicates: string[];
  testDate: string | null;
  reference: string | null;
  analystId: string | null;
  analystName: string | null;
  reportable: string | null;
  oos: boolean;
  alert: boolean;
  oot: boolean;
  /** the result already has a draft, which the import replaces */
  replacesDraft: boolean;
  errors: string[];
}

export interface ImportJob {
  id: string;
  version: number;
  fileName: string;
  sha256: string;
  status: 'VALIDATED' | 'APPLIED' | 'REJECTED' | 'CANCELLED';
  rowsTotal: number;
  rowsValid: number;
  rowsRejected: number;
  createdAt: string;
  createdBy: string;
  appliedAt: string | null;
  /** problems with the file as a whole (format, columns): nothing can be imported */
  fileErrors: string[];
  rows: PreviewRow[];
}

/** The file's bytes as base64 (without the data: prefix). */
export function readBase64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const url = String(reader.result);
      resolve(url.slice(url.indexOf(',') + 1));
    };
    reader.onerror = () => reject(reader.error ?? new Error('The file can’t be read'));
    reader.readAsDataURL(file);
  });
}

export const importsApi = {
  template: (format: 'csv' | 'xlsx', studyId?: string) => apiFile('/api/v1/results/import-template', { format, studyId }),
  upload: (fileName: string, content: string) => api<ImportJob>('POST', '/api/v1/results/imports', { fileName, content }),
  get: (id: string) => api<ImportJob>('GET', `/api/v1/results/imports/${id}`),
  apply: (id: string, expectedVersion: number) =>
    api<ImportJob>('POST', `/api/v1/results/imports/${id}/apply`, { expectedVersion }),
  cancel: (id: string, expectedVersion: number) =>
    api<ImportJob>('POST', `/api/v1/results/imports/${id}/cancel`, { expectedVersion }),
};
