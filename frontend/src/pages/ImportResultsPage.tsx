import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Alert, Badge, Button, Card, FileButton, Group, List, SegmentedControl, Stack, Text } from '@mantine/core';
import type { ColDef, ICellRendererParams } from 'ag-grid-community';
import { importsApi, readBase64, type ImportJob, type PreviewRow } from '../api/imports';
import { testingKeys } from '../api/testing';
import { DataGrid } from '../components/DataGrid';
import { downloadBlob } from '../components/download';
import { FlagBadges } from '../components/FlagBadges';
import { formatInstant } from '../components/format';
import { IconDownload, IconTest } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { PageHeader } from '../components/PageHeader';

const MAX_BYTES = 5 * 1024 * 1024;

const columns: ColDef<PreviewRow>[] = [
  { field: 'line', headerName: 'Line', maxWidth: 80 },
  {
    colId: 'state',
    headerName: 'Import',
    maxWidth: 120,
    valueGetter: (p) => (p.data ? (p.data.errors.length === 0 ? 'OK' : 'REJECTED') : ''),
    cellRenderer: (p: ICellRendererParams<PreviewRow>) =>
      p.data ? (
        <Group h="100%">
          <Badge variant="light" color={p.data.errors.length === 0 ? 'green' : 'red'}>
            {p.data.errors.length === 0 ? (p.data.replacesDraft ? 'replaces draft' : 'OK') : 'rejected'}
          </Badge>
        </Group>
      ) : null,
  },
  { field: 'study', headerName: 'Study', maxWidth: 120 },
  { field: 'timepoint', headerName: 'Time point', maxWidth: 110 },
  {
    colId: 'test',
    headerName: 'Test',
    flex: 1,
    valueGetter: (p) => (p.data ? p.data.testName ?? p.data.testCode : ''),
  },
  {
    colId: 'replicates',
    headerName: 'Replicates',
    flex: 1,
    valueGetter: (p) => (p.data ? p.data.replicates.map((r) => r || '—').join(' · ') : ''),
  },
  {
    colId: 'reportable',
    headerName: 'Reportable',
    maxWidth: 190,
    valueGetter: (p) => p.data?.reportable ?? '',
    cellRenderer: (p: ICellRendererParams<PreviewRow>) =>
      p.data ? (
        <Group h="100%" gap={6} wrap="nowrap">
          <Text size="sm">{p.data.reportable ?? ''}</Text>
          <FlagBadges oos={p.data.oos} alert={p.data.alert} oot={p.data.oot} size="sm" />
        </Group>
      ) : null,
  },
  { field: 'testDate', headerName: 'Test date', maxWidth: 120 },
  { field: 'reference', headerName: 'Reference', maxWidth: 140 },
  { field: 'analystName', headerName: 'Analyst', maxWidth: 140 },
  {
    colId: 'errors',
    headerName: 'Why rejected',
    flex: 2,
    valueGetter: (p) => p.data?.errors.join('; ') ?? '',
    tooltipValueGetter: (p) => p.data?.errors.join('; '),
    cellStyle: { color: 'var(--mantine-color-red-7)' },
  },
];

/**
 * Results import (URS-RES-007): download the template with your open results, fill it in (Excel or any CSV
 * editor), upload it and check the preview: every row is validated as results entry would, with the reportable
 * value and its flags. Import saves the valid rows as drafts, all or nothing; rejected rows say why and are left
 * out. Drafts are then submitted on the results pages.
 */
export function ImportResultsPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [format, setFormat] = useState<'xlsx' | 'csv'>('xlsx');
  const [job, setJob] = useState<ImportJob | null>(null);
  const [filter, setFilter] = useState<'ALL' | 'OK' | 'REJECTED'>('ALL');

  const template = useMutation({
    mutationFn: () => importsApi.template(format),
    onSuccess: ({ blob, filename }) => downloadBlob(blob, filename),
    onError: notifyError,
  });
  const upload = useMutation({
    mutationFn: async (file: File) => {
      if (file.size > MAX_BYTES) {
        throw new Error('The file is larger than 5 MB');
      }
      return importsApi.upload(file.name, await readBase64(file));
    },
    onSuccess: (next) => {
      setJob(next);
      setFilter(next.rowsRejected > 0 ? 'REJECTED' : 'ALL');
    },
    onError: notifyError,
  });
  const apply = useMutation({
    mutationFn: (j: ImportJob) => importsApi.apply(j.id, j.version),
    onSuccess: (next) => {
      setJob(next);
      setFilter('ALL');
      void queryClient.invalidateQueries({ queryKey: testingKeys.worklist });
      void queryClient.invalidateQueries({ queryKey: ['timepoint-results'] });
      void queryClient.invalidateQueries({ queryKey: ['flagged-results'] });
      notifySuccess(`${next.rowsValid} ${next.rowsValid === 1 ? 'result' : 'results'} imported as drafts`);
    },
    onError: notifyError,
  });
  const cancel = useMutation({
    mutationFn: (j: ImportJob) => importsApi.cancel(j.id, j.version),
    onSuccess: () => setJob(null),
    onError: notifyError,
  });

  const rows = (job?.rows ?? []).filter(
    (r) => filter === 'ALL' || (filter === 'OK' ? r.errors.length === 0 : r.errors.length > 0),
  );
  const timepoints = [...new Set((job?.rows ?? []).filter((r) => r.errors.length === 0 && r.timepointId).map((r) => r.timepointId!))];

  return (
    <Stack h="100%">
      <PageHeader
        icon={<IconTest size={24} />}
        title="Import results"
        description="Fill in the template with Excel or any CSV editor, upload it and check the preview before anything is saved."
      />
      <Card withBorder radius="md">
        <Group justify="space-between" wrap="wrap">
          <Group gap="xs">
            <Text size="sm" fw={600}>
              1. Template
            </Text>
            <SegmentedControl size="xs" value={format} onChange={(v) => setFormat(v as typeof format)}
                              data={[{ value: 'xlsx', label: 'Excel' }, { value: 'csv', label: 'CSV' }]} />
            <Button size="xs" variant="default" leftSection={<IconDownload size={16} />} loading={template.isPending}
                    onClick={() => template.mutate()}>
              Download template
            </Button>
            <Text size="xs" c="dimmed">
              your open results in testing, drafts filled in
            </Text>
          </Group>
          <Group gap="xs">
            <Text size="sm" fw={600}>
              2. Upload
            </Text>
            <FileButton accept=".csv,.xlsx,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                        onChange={(f) => f && upload.mutate(f)}>
              {(props) => (
                <Button size="xs" {...props} loading={upload.isPending} disabled={job?.status === 'VALIDATED'}>
                  Choose file…
                </Button>
              )}
            </FileButton>
            <Text size="xs" c="dimmed">
              .xlsx or .csv, at most 5 MB and 2,000 rows
            </Text>
          </Group>
        </Group>
      </Card>

      {job && (
        <Card withBorder radius="md">
          <Group justify="space-between" wrap="wrap">
            <div>
              <Text fw={600}>
                {job.fileName}
              </Text>
              <Text size="xs" c="dimmed">
                uploaded {formatInstant(job.createdAt)} by {job.createdBy} · SHA-256 {job.sha256.slice(0, 16)}…
                {job.appliedAt ? ` · imported ${formatInstant(job.appliedAt)}` : ''}
              </Text>
            </div>
            <Group gap="xs">
              <Badge variant="light" color="green">
                {job.rowsValid} OK
              </Badge>
              <Badge variant="light" color={job.rowsRejected > 0 ? 'red' : 'gray'}>
                {job.rowsRejected} rejected
              </Badge>
              {job.status === 'VALIDATED' && (
                <>
                  <Button size="xs" variant="default" loading={cancel.isPending} onClick={() => cancel.mutate(job)}>
                    Cancel
                  </Button>
                  <Button size="xs" loading={apply.isPending} disabled={job.rowsValid === 0} onClick={() => apply.mutate(job)}>
                    Import {job.rowsValid} {job.rowsValid === 1 ? 'result' : 'results'} as drafts
                  </Button>
                </>
              )}
              {job.status === 'APPLIED' && (
                <Button size="xs" variant="default" onClick={() => setJob(null)}>
                  Import another file
                </Button>
              )}
            </Group>
          </Group>
          {job.fileErrors.length > 0 && (
            <Alert color="red" mt="sm" title="The file can’t be imported">
              <List size="sm">
                {job.fileErrors.map((e) => (
                  <List.Item key={e}>{e}</List.Item>
                ))}
              </List>
              <Button size="xs" mt="sm" variant="default" onClick={() => setJob(null)}>
                Choose another file
              </Button>
            </Alert>
          )}
          {job.status === 'VALIDATED' && job.rowsRejected > 0 && job.rowsValid > 0 && (
            <Text size="sm" c="dimmed" mt="sm">
              Rejected rows are left out. Correct them in the file and import it again, or enter them on the results page.
            </Text>
          )}
          {job.status === 'APPLIED' && (
            <Alert color="green" mt="sm" variant="light">
              Saved as drafts. Check and submit them for review on the results{' '}
              {timepoints.length === 1 ? 'page' : 'pages'}:{' '}
              {timepoints.map((id, i) => {
                const row = job.rows.find((r) => r.timepointId === id)!;
                return (
                  <Button key={id} size="compact-xs" variant="subtle" ml={i ? 4 : 0}
                          onClick={() => void navigate({ to: '/results/$timepointId', params: { timepointId: id } })}>
                    {row.study} {row.timepoint}
                  </Button>
                );
              })}
            </Alert>
          )}
        </Card>
      )}

      {job && job.rows.length > 0 && (
        <>
          <Group justify="flex-end">
            <SegmentedControl size="xs" value={filter} onChange={(v) => setFilter(v as typeof filter)}
                              data={[{ value: 'ALL', label: `All (${job.rowsTotal})` }, { value: 'OK', label: 'OK' },
                                     { value: 'REJECTED', label: 'Rejected' }]} />
          </Group>
          <DataGrid rows={rows} columns={columns} rowId={(r) => String(r.line)} emptyMessage="No rows." />
        </>
      )}
    </Stack>
  );
}
