import { api, apiDownload } from './http';
import type { Signature } from './types';

/** A generated report (backend ReportService.Report): stored write-once with its SHA-256 (URS-RPT-005). */
export interface Report {
  id: string;
  version: number;
  documentNumber: string;
  reportCode: string;
  reportVersion: string;
  title: string;
  format: string;
  status: 'COMPLETED' | 'SIGNED';
  siteCode: string | null;
  sizeBytes: number;
  sha256: string;
  generatedAt: string;
  generatedBy: string;
  parameters: Record<string, unknown>;
  signatures: Signature[];
  canSign: boolean;
}

export const reportKeys = {
  all: ['reports'] as const,
  list: ['reports', 'list'] as const,
};

export const reportsApi = {
  list: () => api<Report[]>('GET', '/api/v1/reports'),
  get: (id: string) => api<Report>('GET', `/api/v1/reports/${id}`),
  generate: (reportCode: string, parameters: Record<string, unknown>) =>
    api<Report>('POST', '/api/v1/reports', { reportCode, parameters }),
  sign: (id: string, expectedVersion: number, comment?: string) =>
    api<Report>('POST', `/api/v1/reports/${id}/sign`, { expectedVersion, comment }),
  /** the stored PDF; the server checked it against its SHA-256 before sending it */
  file: (id: string) => apiDownload(`/api/v1/reports/${id}/file`),
};
