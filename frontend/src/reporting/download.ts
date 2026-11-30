import { downloadBlob } from '../components/download';
import { reportsApi, type Report } from '../api/reports';

/** Downloads a stored report (the server checked its SHA-256) under its document number. */
export async function downloadReport(report: Pick<Report, 'id' | 'documentNumber'>): Promise<void> {
  const file = await reportsApi.file(report.id);
  downloadBlob(file.blob, file.filename || `${report.documentNumber}.pdf`);
}
