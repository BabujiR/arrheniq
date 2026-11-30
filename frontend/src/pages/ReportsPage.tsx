import { useEffect, useRef } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useSearch } from '@tanstack/react-router';
import { Button, Group, Text, Tooltip } from '@mantine/core';
import type { ColDef, ICellRendererParams } from 'ag-grid-community';
import { ApiError } from '../api/http';
import { reportKeys, reportsApi, type Report } from '../api/reports';
import { goToReauth } from '../auth/navigation';
import { DataGrid } from '../components/DataGrid';
import { formatInstant } from '../components/format';
import { IconDownload, IconReport, IconSignature } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { PageHeader } from '../components/PageHeader';
import { StatusBadge } from '../components/StatusBadge';
import { downloadReport } from '../reporting/download';
import { rememberPendingSignature, takeAnyPendingSignature } from '../signing/pendingSignature';

const REPORT_NAMES: Record<string, string> = {
  SPECIFICATION: 'Specification',
};

function startSigning(r: Report) {
  rememberPendingSignature({ recordType: 'GENERATED_REPORT', recordId: r.id, expectedVersion: r.version, comment: '', createdAt: Date.now() });
  goToReauth('SIGN', '/reports?signing=1', { recordType: 'GENERATED_REPORT', recordId: r.id, recordVersion: r.version });
}

const download = (r: Report) => {
  downloadReport(r).catch(notifyError);
};

const columns: ColDef<Report>[] = [
  { field: 'documentNumber', headerName: 'Document', maxWidth: 160 },
  { field: 'title', headerName: 'Title', flex: 2, tooltipField: 'title' },
  {
    colId: 'report',
    headerName: 'Report',
    maxWidth: 170,
    valueGetter: (p) => (p.data ? `${REPORT_NAMES[p.data.reportCode] ?? p.data.reportCode} · ${p.data.reportVersion}` : ''),
  },
  {
    field: 'status',
    headerName: 'Status',
    maxWidth: 130,
    cellRenderer: (p: ICellRendererParams<Report>) =>
      p.data ? (
        <Group h="100%">
          <StatusBadge status={p.data.status} />
        </Group>
      ) : null,
  },
  {
    field: 'generatedAt',
    headerName: 'Generated',
    maxWidth: 180,
    sort: 'desc',
    valueFormatter: (p) => (p.value ? formatInstant(p.value as string) : ''),
  },
  { field: 'generatedBy', headerName: 'By', maxWidth: 160 },
  { field: 'siteCode', headerName: 'Site', maxWidth: 90 },
  {
    colId: 'sha',
    headerName: 'SHA-256',
    maxWidth: 130,
    valueGetter: (p) => p.data?.sha256 ?? '',
    valueFormatter: (p) => (p.value ? `${(p.value as string).slice(0, 12)}…` : ''),
    tooltipValueGetter: (p) => p.data?.sha256 ?? '',
  },
  {
    colId: 'actions',
    headerName: '',
    minWidth: 230,
    sortable: false,
    filter: false,
    cellRenderer: (p: ICellRendererParams<Report>) =>
      p.data ? (
        <Group h="100%" gap={6} wrap="nowrap">
          <Button size="compact-xs" variant="light" leftSection={<IconDownload size={14} />} onClick={() => download(p.data!)}>
            PDF
          </Button>
          {p.data.canSign && (
            <Tooltip label="Signing asks for your password again; the signature covers this document's hash">
              <Button size="compact-xs" color="teal" leftSection={<IconSignature size={14} />} onClick={() => startSigning(p.data!)}>
                Approve and sign
              </Button>
            </Tooltip>
          )}
        </Group>
      ) : null,
  },
];

/**
 * Generated reports at your sites, newest first (URS-RPT-001/005): each one stored as generated, under its
 * document number and SHA-256; downloads are checked against the hash. Reports are generated from their records
 * (e.g. a specification version).
 */
export function ReportsPage() {
  const navigate = useNavigate();
  const search = useSearch({ strict: false }) as { signing?: string };
  const queryClient = useQueryClient();
  const list = useQuery({ queryKey: reportKeys.list, queryFn: () => reportsApi.list() });
  const sign = useMutation({
    mutationFn: (p: { id: string; version: number }) => reportsApi.sign(p.id, p.version),
    onSuccess: (r) => {
      void queryClient.invalidateQueries({ queryKey: reportKeys.all });
      notifySuccess(`${r.documentNumber} signed`);
    },
    onError: notifyError,
  });

  // back from re-authentication: apply the signature once
  const handled = useRef(false);
  useEffect(() => {
    if (handled.current || search.signing !== '1') {
      return;
    }
    handled.current = true;
    void navigate({ to: '/reports', search: {}, replace: true });
    const p = takeAnyPendingSignature();
    if (p && p.recordType === 'GENERATED_REPORT') {
      sign.mutate({ id: p.recordId, version: p.expectedVersion });
    } else {
      notifyError(new ApiError(401, 'ARQ-AUTH-REAUTH', 'The signing request expired; sign again'));
    }
  }, [search.signing]);

  return (
    <>
      <PageHeader
        icon={<IconReport size={24} />}
        title="Reports"
        description="Generated reports, stored exactly as generated under their document number and hash. Generate a report from its record, e.g. a specification version."
      />
      <DataGrid
        rows={list.data ?? []}
        columns={columns}
        rowId={(r) => r.id}
        loading={list.isPending}
        emptyMessage="No reports generated yet."
      />
      <Text size="xs" c="dimmed" mt="xs">
        Every download is checked against the stored SHA-256 and recorded in the audit trail.
      </Text>
    </>
  );
}
