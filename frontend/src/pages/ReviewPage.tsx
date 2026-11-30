import { useQuery } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Badge, Group, Text } from '@mantine/core';
import type { ColDef, ICellRendererParams } from 'ag-grid-community';
import { resultKeys, resultsApi, type ReviewItem } from '../api/results';
import { DataGrid } from '../components/DataGrid';
import { FLAG_COLORS } from '../components/FlagBadges';
import { formatInstant } from '../components/format';
import { IconReview } from '../components/icons';
import { PageHeader } from '../components/PageHeader';

const columns: ColDef<ReviewItem>[] = [
  {
    colId: 'step',
    headerName: 'Next step',
    maxWidth: 150,
    valueGetter: (p) => p.data?.nextStep ?? '',
    cellRenderer: (p: ICellRendererParams<ReviewItem>) =>
      p.data ? (
        <Group h="100%">
          <Badge variant="light" color={p.data.nextStep === 'REVIEW' ? 'yellow' : 'lime'}>
            {p.data.nextStep === 'REVIEW' ? 'Review (level 1)' : 'Approve'}
          </Badge>
        </Group>
      ) : null,
  },
  { field: 'studyCode', headerName: 'Study', maxWidth: 120 },
  { field: 'label', headerName: 'Time point', maxWidth: 110 },
  {
    colId: 'product',
    headerName: 'Product · lot',
    flex: 1,
    valueGetter: (p) => (p.data ? `${p.data.productCode} · lot ${p.data.lotNumber}` : ''),
  },
  { field: 'conditionLabel', headerName: 'Condition', flex: 1, tooltipField: 'conditionLabel' },
  {
    colId: 'waiting',
    headerName: 'Tests waiting',
    maxWidth: 170,
    valueGetter: (p) => (p.data ? p.data.awaitingReview + p.data.awaitingApproval : 0),
    valueFormatter: (p) =>
      p.data
        ? [p.data.awaitingReview && `${p.data.awaitingReview} to review`, p.data.awaitingApproval && `${p.data.awaitingApproval} to approve`]
            .filter(Boolean)
            .join(' · ')
        : '',
  },
  {
    colId: 'exceptions',
    headerName: 'Exceptions',
    maxWidth: 200,
    valueGetter: (p) => (p.data ? p.data.oos * 100 + p.data.oot * 10 + p.data.alert : 0),
    cellRenderer: (p: ICellRendererParams<ReviewItem>) =>
      p.data ? (
        <Group h="100%" gap={4} wrap="nowrap">
          {p.data.oos > 0 && <Badge size="sm" color={FLAG_COLORS.OOS}>{p.data.oos} OOS</Badge>}
          {p.data.oot > 0 && <Badge size="sm" color={FLAG_COLORS.OOT}>{p.data.oot} OOT</Badge>}
          {p.data.alert > 0 && <Badge size="sm" color={FLAG_COLORS.ALERT}>{p.data.alert} alert</Badge>}
          {p.data.oos + p.data.oot + p.data.alert === 0 && <Text size="xs" c="dimmed">none flagged</Text>}
        </Group>
      ) : null,
  },
  {
    colId: 'since',
    headerName: 'Waiting since',
    maxWidth: 180,
    valueGetter: (p) => p.data?.waitingSince ?? '',
    valueFormatter: (p) => (p.value ? formatInstant(p.value as string) : ''),
  },
  { field: 'siteCode', headerName: 'Site', maxWidth: 90 },
];

/**
 * Results waiting for your review (level 1) or approval (final) at your sites, oldest first (URS-REV-001/002).
 * Open a time point to see its results with their exceptions, select tests and sign.
 */
export function ReviewPage() {
  const navigate = useNavigate();
  const queue = useQuery({ queryKey: resultKeys.review, queryFn: () => resultsApi.reviewQueue() });
  return (
    <>
      <PageHeader
        icon={<IconReview size={24} />}
        title="Review"
        description="Results waiting for your review or approval, oldest first. Open a time point to review its results by exception and sign."
      />
      <DataGrid
        rows={queue.data ?? []}
        columns={columns}
        rowId={(r) => r.timepointId}
        loading={queue.isPending}
        emptyMessage="Nothing waiting for you."
        onRowClick={(r) => void navigate({ to: '/results/$timepointId', params: { timepointId: r.timepointId } })}
      />
    </>
  );
}
