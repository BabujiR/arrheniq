import { useQuery } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Alert, Badge, Button, Group } from '@mantine/core';
import type { ColDef, ICellRendererParams } from 'ag-grid-community';
import { evaluationKeys, evaluationsApi, type EvaluationSummary } from '../api/evaluations';
import { useSession } from '../auth/SessionProvider';
import { DataGrid } from '../components/DataGrid';
import { formatInstant } from '../components/format';
import { IconChart, IconPlus } from '../components/icons';
import { PageHeader } from '../components/PageHeader';
import { StatusBadge } from '../components/StatusBadge';

const columns: ColDef<EvaluationSummary>[] = [
  {
    field: 'status',
    headerName: 'Status',
    maxWidth: 130,
    cellRenderer: (p: ICellRendererParams<EvaluationSummary>) =>
      p.data ? (
        <Group h="100%">
          <StatusBadge status={p.data.status} />
        </Group>
      ) : null,
  },
  { field: 'title', headerName: 'Evaluation', flex: 2, tooltipField: 'title' },
  {
    colId: 'method',
    headerName: 'Method',
    maxWidth: 170,
    valueGetter: (p) => (p.data ? (p.data.parityMode ? 'eSTAR parity' : 'ICH Q1E') : ''),
    cellRenderer: (p: ICellRendererParams<EvaluationSummary>) =>
      p.data ? (
        <Group h="100%">
          <Badge variant="light" color={p.data.parityMode ? 'gray' : 'arqIndigo'}>
            {p.data.parityMode ? 'eSTAR parity' : 'ICH Q1E'}
          </Badge>
        </Group>
      ) : null,
  },
  { field: 'productCode', headerName: 'Product', maxWidth: 130 },
  { field: 'testName', headerName: 'Test', flex: 1, tooltipField: 'testName' },
  { field: 'conditionCode', headerName: 'Condition', maxWidth: 130 },
  { field: 'lots', headerName: 'Lots', flex: 1, tooltipField: 'lots' },
  { field: 'createdBy', headerName: 'Run by', maxWidth: 160 },
  {
    field: 'createdAt',
    headerName: 'Run on',
    maxWidth: 180,
    sort: 'desc',
    valueFormatter: (p) => (p.value ? formatInstant(p.value as string) : ''),
  },
  { field: 'signedBy', headerName: 'Signed by', maxWidth: 160 },
];

/**
 * Stability evaluations at your sites, newest first (URS-EVA-005): regression and shelf life from approved results,
 * each a stored snapshot of its input and output, signed by a second person.
 */
export function EvaluationsPage() {
  const navigate = useNavigate();
  const { can } = useSession();
  const list = useQuery({ queryKey: evaluationKeys.list, queryFn: () => evaluationsApi.list() });
  const engine = useQuery({ queryKey: evaluationKeys.engine, queryFn: () => evaluationsApi.engine(), enabled: can('evaluation.run') });
  return (
    <>
      <PageHeader
        icon={<IconChart size={24} />}
        title="Evaluations"
        description="Regression and shelf life from approved results. Each evaluation keeps its input and output as run, and is signed by a second person."
        actions={
          can('evaluation.run') && (
            <Button leftSection={<IconPlus />} onClick={() => void navigate({ to: '/evaluations/new' })}>
              New evaluation
            </Button>
          )
        }
      />
      {engine.data && !engine.data.available && (
        <Alert color="orange" mb="sm" title="The statistics engine is not reachable">
          {engine.data.message} New evaluations cannot be run until it is back; stored evaluations are unaffected.
        </Alert>
      )}
      <DataGrid
        rows={list.data ?? []}
        columns={columns}
        rowId={(r) => r.id}
        loading={list.isPending}
        emptyMessage="No evaluations yet."
        onRowClick={(r) => void navigate({ to: '/evaluations/$evaluationId', params: { evaluationId: r.id } })}
      />
    </>
  );
}
