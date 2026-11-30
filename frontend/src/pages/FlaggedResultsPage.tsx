import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Group, SegmentedControl, Text } from '@mantine/core';
import type { ColDef, ICellRendererParams } from 'ag-grid-community';
import { resultKeys, resultsApi, type FlaggedResult, type Flag } from '../api/results';
import { DataGrid } from '../components/DataGrid';
import { FlagBadges } from '../components/FlagBadges';
import { IconFlag } from '../components/icons';
import { PageHeader } from '../components/PageHeader';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../scheduling/pullDates';

function specification(r: FlaggedResult): string {
  if (r.lowerLimit !== null && r.upperLimit !== null) {
    return `${r.lowerLimit} – ${r.upperLimit}`;
  }
  if (r.lowerLimit !== null) {
    return `≥ ${r.lowerLimit}`;
  }
  return r.upperLimit !== null ? `≤ ${r.upperLimit}` : '';
}

const columns: ColDef<FlaggedResult>[] = [
  {
    colId: 'flags',
    headerName: 'Flags',
    maxWidth: 150,
    valueGetter: (p) => (p.data ? [p.data.oos && 'OOS', p.data.alert && 'ALERT', p.data.oot && 'OOT'].filter(Boolean).join(' ') : ''),
    cellRenderer: (p: ICellRendererParams<FlaggedResult>) =>
      p.data ? (
        <Group h="100%">
          <FlagBadges oos={p.data.oos} alert={p.data.alert} oot={p.data.oot} reason={p.data.flagReason} size="sm" />
        </Group>
      ) : null,
  },
  { field: 'studyCode', headerName: 'Study', maxWidth: 110 },
  { field: 'label', headerName: 'Time point', maxWidth: 110 },
  {
    colId: 'product',
    headerName: 'Product · lot',
    flex: 1,
    valueGetter: (p) => (p.data ? `${p.data.productCode} · lot ${p.data.lotNumber}` : ''),
  },
  { field: 'conditionLabel', headerName: 'Condition', flex: 1, tooltipField: 'conditionLabel' },
  { field: 'testName', headerName: 'Test', flex: 1, tooltipField: 'testName' },
  {
    colId: 'result',
    headerName: 'Result',
    maxWidth: 130,
    valueGetter: (p) => (p.data?.reportable ? `${p.data.reportable}${p.data.unit ? ` ${p.data.unit}` : ''}` : ''),
  },
  { colId: 'spec', headerName: 'Specification', maxWidth: 140, valueGetter: (p) => (p.data ? specification(p.data) : '') },
  { field: 'flagReason', headerName: 'Why', flex: 2, tooltipField: 'flagReason' },
  {
    colId: 'testDate',
    headerName: 'Tested',
    maxWidth: 130,
    valueGetter: (p) => p.data?.testDate ?? '',
    valueFormatter: (p) => (p.value ? formatDay(p.value as string) : ''),
  },
  {
    colId: 'status',
    headerName: 'State',
    maxWidth: 130,
    valueGetter: (p) => p.data?.status ?? '',
    cellRenderer: (p: ICellRendererParams<FlaggedResult>) =>
      p.data ? (
        <Group h="100%">
          <StatusBadge status={p.data.status} />
        </Group>
      ) : null,
  },
  {
    colId: 'investigation',
    headerName: 'Investigation',
    maxWidth: 160,
    valueGetter: (p) => p.data?.investigationRef ?? '',
    cellRenderer: (p: ICellRendererParams<FlaggedResult>) =>
      p.data ? (
        <Group h="100%">
          <Text size="sm" c={p.data.investigationRef ? undefined : 'dimmed'}>
            {p.data.investigationRef ?? (p.data.oos || p.data.oot ? 'not linked' : '—')}
          </Text>
        </Group>
      ) : null,
  },
  { field: 'siteCode', headerName: 'Site', maxWidth: 90 },
];

/**
 * OOS, alert and OOT results at the user's sites (URS-OOT-001; eSTAR out-of-specification and out-of-trend
 * reports), newest first. Open one to see its time point's results and link the investigation.
 */
export function FlaggedResultsPage() {
  const navigate = useNavigate();
  const [flag, setFlag] = useState<Flag | 'ALL'>('ALL');
  const list = useQuery({ queryKey: resultKeys.flagged(flag), queryFn: () => resultsApi.flagged(flag) });

  return (
    <>
      <PageHeader
        icon={<IconFlag size={24} />}
        title="OOS / OOT"
        description="Results outside the specification, the alert limits or the trend, at your sites. Open one to see the time point and link its investigation."
        actions={
          <SegmentedControl
            size="xs"
            value={flag}
            onChange={(v) => setFlag(v as typeof flag)}
            data={[
              { value: 'ALL', label: 'All' },
              { value: 'OOS', label: 'OOS' },
              { value: 'OOT', label: 'OOT' },
              { value: 'ALERT', label: 'Alert' },
            ]}
          />
        }
      />
      <DataGrid
        rows={list.data ?? []}
        columns={columns}
        rowId={(r) => r.resultId}
        loading={list.isPending}
        emptyMessage="No flagged results."
        onRowClick={(r) => void navigate({ to: '/results/$timepointId', params: { timepointId: r.timepointId } })}
      />
    </>
  );
}
