import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Badge, Button, Group, Modal, SegmentedControl, Stack, Text, TextInput } from '@mantine/core';
import type { ColDef, ICellRendererParams } from 'ag-grid-community';
import { ApiError } from '../api/http';
import { studyKeys } from '../api/studies';
import { testingApi, testingKeys, type TestingItem } from '../api/testing';
import { useSession } from '../auth/SessionProvider';
import { DataGrid } from '../components/DataGrid';
import { toFormErrors } from '../components/formErrors';
import { IconTest } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { PageHeader } from '../components/PageHeader';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay, todayIso } from '../scheduling/pullDates';

const columns: ColDef<TestingItem>[] = [
  {
    colId: 'status',
    headerName: 'State',
    maxWidth: 140,
    valueGetter: (p) => p.data?.status ?? '',
    cellRenderer: (p: ICellRendererParams<TestingItem>) =>
      p.data ? (
        <Group h="100%">
          <StatusBadge status={p.data.status} />
        </Group>
      ) : null,
  },
  { field: 'studyCode', headerName: 'Study', maxWidth: 110 },
  { field: 'label', headerName: 'Time point', maxWidth: 115 },
  {
    colId: 'product',
    headerName: 'Product · lot',
    flex: 2,
    valueGetter: (p) => (p.data ? `${p.data.productCode} · lot ${p.data.lotNumber}` : ''),
    tooltipValueGetter: (p) => p.data?.productName,
  },
  { field: 'conditionLabel', headerName: 'Condition', flex: 2, tooltipField: 'conditionLabel' },
  {
    colId: 'pulled',
    headerName: 'Pulled',
    maxWidth: 150,
    valueGetter: (p) => p.data?.pulledOn ?? '',
    valueFormatter: (p) => (p.value ? formatDay(p.value as string) : ''),
  },
  {
    colId: 'waiting',
    headerName: 'Waiting',
    maxWidth: 170,
    valueGetter: (p) => p.data?.daysWaiting ?? 0,
    cellRenderer: (p: ICellRendererParams<TestingItem>) =>
      p.data ? (
        <Group h="100%" gap={6} wrap="nowrap">
          {p.data.status === 'PULLED' ? (
            <Badge size="sm" variant="light" color={p.data.daysWaiting > 1 ? 'orange' : 'gray'}>
              not started · {p.data.daysWaiting} d
            </Badge>
          ) : (
            <Text size="xs">
              since {formatDay(p.data.testingStartedOn!)} ({p.data.daysWaiting} d)
            </Text>
          )}
        </Group>
      ) : null,
  },
  {
    colId: 'tests',
    headerName: 'Tests',
    maxWidth: 110,
    valueGetter: (p) => (p.data ? `${p.data.testsEntered} / ${p.data.testsPlanned}` : ''),
    headerTooltip: 'results entered / tests planned',
  },
  { field: 'siteCode', headerName: 'Site', maxWidth: 90 },
];

/**
 * The testing work list (URS-RES-001, eSTAR "Pending Stability Requests"): pulled samples waiting for testing and
 * those in testing, at the user's sites. Tick pulled ones and start their testing on a date.
 */
export function TestingPage() {
  const { can } = useSession();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const canStart = can('result.enter');
  const worklist = useQuery({ queryKey: testingKeys.worklist, queryFn: () => testingApi.worklist() });
  const [state, setState] = useState<'ALL' | 'PULLED' | 'IN_TESTING'>('ALL');
  const [selected, setSelected] = useState<TestingItem[]>([]);
  const [starting, setStarting] = useState(false);
  const [date, setDate] = useState(todayIso());
  const [errors, setErrors] = useState<Record<string, string>>({});
  const rows = (worklist.data ?? []).filter((r) => state === 'ALL' || r.status === state);
  const waiting = (worklist.data ?? []).filter((r) => r.status === 'PULLED').length;

  const start = useMutation({
    mutationFn: () =>
      testingApi.start(date, selected.map((r) => ({ timepointId: r.timepointId, expectedVersion: r.version }))),
    onSuccess: (next) => {
      queryClient.setQueryData(testingKeys.worklist, next);
      void queryClient.invalidateQueries({ queryKey: studyKeys.all });
      for (const id of new Set(selected.map((r) => r.studyId))) {
        void queryClient.invalidateQueries({ queryKey: studyKeys.schedule(id) });
      }
      notifySuccess(`Testing started for ${selected.length} ${selected.length === 1 ? 'time point' : 'time points'}`);
      setSelected([]);
      setStarting(false);
    },
    onError: (error) => {
      if (error instanceof ApiError && error.status === 400) {
        setErrors(toFormErrors(error.errors));
      }
      notifyError(error);
    },
  });

  return (
    <>
      <PageHeader
        icon={<IconTest size={24} />}
        title="Testing"
        description="Pulled samples waiting for testing, and those in testing, at your sites. Open a time point in testing to enter its results."
        actions={
          <>
            <SegmentedControl
              size="xs"
              value={state}
              onChange={(v) => setState(v as typeof state)}
              data={[
                { value: 'ALL', label: 'All' },
                { value: 'PULLED', label: `Not started (${waiting})` },
                { value: 'IN_TESTING', label: 'In testing' },
              ]}
            />
            {can('result.import') && (
              <Button variant="default" onClick={() => void navigate({ to: '/import-results' })}>
                Import results
              </Button>
            )}
            {canStart && (
              <Button disabled={selected.length === 0} onClick={() => { setErrors({}); setStarting(true); }}>
                Start testing{selected.length > 0 ? ` (${selected.length})` : ''}
              </Button>
            )}
          </>
        }
      />
      <DataGrid
        rows={rows}
        columns={columns}
        rowId={(r) => r.timepointId}
        loading={worklist.isPending}
        emptyMessage="Nothing waiting for testing."
        onRowClick={(r) =>
          r.status === 'IN_TESTING'
            ? void navigate({ to: '/results/$timepointId', params: { timepointId: r.timepointId } })
            : void navigate({ to: '/studies/$studyId', params: { studyId: r.studyId } })
        }
        onSelectionChange={canStart ? setSelected : undefined}
        selectable={(r) => r.status === 'PULLED'}
      />
      <Modal opened={starting} onClose={() => setStarting(false)} centered title="Start testing">
        <Stack>
          <Text size="sm">
            {selected.map((r) => `${r.studyCode} ${r.label}`).join(', ')}: the date testing started (not before the
            pull, not after today). It goes into the audit trail.
          </Text>
          <TextInput type="date" label="Testing started on" withAsterisk value={date} max={todayIso()}
                     onChange={(e) => setDate(e.currentTarget.value)} error={errors.startedOn} />
          <Group justify="flex-end">
            <Button variant="default" onClick={() => setStarting(false)}>
              Cancel
            </Button>
            <Button loading={start.isPending} disabled={!date} onClick={() => start.mutate()}>
              Start testing
            </Button>
          </Group>
        </Stack>
      </Modal>
    </>
  );
}
