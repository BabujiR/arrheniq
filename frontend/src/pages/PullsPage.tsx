import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import {
  Alert,
  Badge,
  Box,
  Button,
  Group,
  Paper,
  SegmentedControl,
  Select,
  SimpleGrid,
  Stack,
  Text,
  Tooltip,
  UnstyledButton,
} from '@mantine/core';
import type { ColDef, ICellRendererParams } from 'ag-grid-community';
import { pullKeys, schedulingApi } from '../api/scheduling';
import type { PullCalendar, PullItem, PullState } from '../api/types';
import { DataGrid } from '../components/DataGrid';
import { IconDownload, IconPull } from '../components/icons';
import { PageHeader } from '../components/PageHeader';
import { StatusBadge } from '../components/StatusBadge';
import { useSession } from '../auth/SessionProvider';
import { PullModal } from '../scheduling/PullModal';
import { formatDay, ruleText, todayIso } from '../scheduling/pullDates';
import {
  type PullTarget,
  addDays,
  addMonths,
  isWeekend,
  monthGrid,
  monthStart,
  monthTitle,
  pullsCsv,
  weekStart,
  weekTitle,
} from '../scheduling/pullCalendar';

type View = 'week' | 'month';
type StateFilter = 'ALL' | 'OVERDUE' | 'DUE' | 'UPCOMING';

const STATE_COLORS: Partial<Record<PullState, string>> = { OVERDUE: 'red', DUE: 'yellow', UPCOMING: 'blue' };

const baseColumns: ColDef<PullItem>[] = [
  {
    colId: 'pullDate',
    headerName: 'Pull date',
    minWidth: 150,
    maxWidth: 170,
    valueGetter: (p) => p.data?.pullDate ?? '',
    cellRenderer: (p: ICellRendererParams<PullItem>) =>
      p.data ? (
        <Tooltip label={ruleText(p.data.ruleApplied)} disabled={!p.data.ruleApplied} withArrow>
          <span>
            {formatDay(p.data.pullDate)}
            {p.data.ruleApplied ? ' *' : ''}
          </span>
        </Tooltip>
      ) : null,
  },
  {
    colId: 'window',
    headerName: 'Window',
    minWidth: 150,
    maxWidth: 180,
    valueGetter: (p) => (p.data ? `${shortDay(p.data.windowFrom)} – ${shortDay(p.data.windowTo)}` : ''),
  },
  {
    colId: 'state',
    headerName: 'State',
    maxWidth: 130,
    valueGetter: (p) => p.data?.state ?? '',
    cellRenderer: (p: ICellRendererParams<PullItem>) =>
      p.data ? (
        <Group h="100%">
          <StatusBadge status={p.data.state} />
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
    colId: 'chamber',
    headerName: 'Chamber',
    maxWidth: 120,
    valueGetter: (p) => p.data?.storageLocationCode ?? '',
    tooltipValueGetter: (p) => p.data?.storageLocationLabel,
  },
  { field: 'unitsPlanned', headerName: 'Units', maxWidth: 90, type: 'rightAligned' },
  { field: 'siteCode', headerName: 'Site', maxWidth: 90 },
];

function target(p: PullItem): PullTarget {
  return {
    timepointId: p.timepointId,
    version: p.version,
    studyId: p.studyId,
    studyCode: p.studyCode,
    label: p.label,
    unitsPlanned: p.unitsPlanned,
    windowFrom: p.windowFrom,
    windowTo: p.windowTo,
    backEntered: p.state === 'BACK_ENTRY',
  };
}

function shortDay(iso: string): string {
  return formatDay(iso).replace(/ \d{4}$/, '');
}

function download(name: string, text: string) {
  const url = URL.createObjectURL(new Blob([text], { type: 'text/csv;charset=utf-8' }));
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  a.click();
  URL.revokeObjectURL(url);
}

/**
 * The pull work list and calendar (URS-SCH-005): what has to come out of the chambers this week or month, across
 * all studies at the user's sites. Overdue pulls are always listed first, whatever the range.
 */
export function PullsPage() {
  const navigate = useNavigate();
  const { can } = useSession();
  const canPull = can('pull.perform');
  const today = todayIso();
  const [selected, setSelected] = useState<PullItem[]>([]);
  const [pulling, setPulling] = useState<PullItem[]>([]);
  const columns = useMemo<ColDef<PullItem>[]>(
    () =>
      canPull
        ? [
            ...baseColumns,
            {
              colId: 'pull',
              headerName: '',
              maxWidth: 90,
              minWidth: 90,
              sortable: false,
              filter: false,
              cellRenderer: (p: ICellRendererParams<PullItem>) =>
                p.data && p.data.unitsPlanned > 0 ? (
                  <Group h="100%">
                    <Button size="compact-xs" variant="light" onClick={() => setPulling([p.data!])}>
                      Pull
                    </Button>
                  </Group>
                ) : null,
            },
          ]
        : baseColumns,
    [canPull],
  );
  const [view, setView] = useState<View>('week');
  const [anchor, setAnchor] = useState(() => weekStart(today));
  const [site, setSite] = useState<string | null>(null);
  const [chamber, setChamber] = useState<string | null>(null);
  const [state, setState] = useState<StateFilter>('ALL');

  const grid = useMemo(() => monthGrid(anchor), [anchor]);
  const from = view === 'week' ? anchor : grid[0]![0]!;
  const to = view === 'week' ? addDays(anchor, 6) : grid.at(-1)![6]!;
  const calendar = useQuery({ queryKey: pullKeys.range(from, to), queryFn: () => schedulingApi.pulls(from, to) });

  const all = calendar.data?.pulls ?? [];
  const sites = [...new Map(all.map((p) => [p.siteId, p.siteCode])).entries()];
  const chambers = [...new Map(all.map((p) => [p.storageLocationCode, p.storageLocationLabel])).entries()];
  const pulls = all.filter(
    (p) =>
      (!site || p.siteId === site) &&
      (!chamber || p.storageLocationCode === chamber) &&
      (state === 'ALL' || p.state === state),
  );
  const overdue = all.filter((p) => p.state === 'OVERDUE' && (!site || p.siteId === site)).length;

  const switchView = (v: string) => {
    setView(v as View);
    setAnchor(v === 'week' ? weekStart(view === 'week' ? anchor : today) : monthStart(view === 'week' ? addDays(anchor, 3) : today));
  };
  const step = (n: number) => setAnchor(view === 'week' ? addDays(anchor, 7 * n) : addMonths(anchor, n));
  const thisPeriod = () => setAnchor(view === 'week' ? weekStart(today) : monthStart(today));
  const open = (p: PullItem) => void navigate({ to: '/studies/$studyId', params: { studyId: p.studyId } });

  return (
    <>
      <PageHeader
        icon={<IconPull size={24} />}
        title="Pulls"
        description="What comes out of the chambers when, across all studies at your sites. Overdue pulls first; tick several to record them together."
        actions={
          <>
            <SegmentedControl
              size="xs"
              value={view}
              onChange={switchView}
              data={[
                { value: 'week', label: 'Week list' },
                { value: 'month', label: 'Month' },
              ]}
            />
            {canPull && selected.length > 0 && (
              <Button onClick={() => setPulling(selected)}>
                Record {selected.length} {selected.length === 1 ? 'pull' : 'pulls'}
              </Button>
            )}
            <Button
              variant="default"
              leftSection={<IconDownload />}
              disabled={pulls.length === 0}
              onClick={() => download(`pulls-${from}-to-${to}.csv`, pullsCsv(pulls))}
            >
              Export CSV
            </Button>
          </>
        }
      />

      <Group justify="space-between" mb="sm" wrap="wrap" gap="sm">
        <Group gap="xs">
          <Button variant="default" size="xs" onClick={() => step(-1)} aria-label="Previous">
            ‹
          </Button>
          <Button variant="default" size="xs" onClick={thisPeriod}>
            {view === 'week' ? 'This week' : 'This month'}
          </Button>
          <Button variant="default" size="xs" onClick={() => step(1)} aria-label="Next">
            ›
          </Button>
          <Text fw={600} ml="xs">
            {view === 'week' ? weekTitle(anchor) : monthTitle(anchor)}
          </Text>
        </Group>
        <Group gap="xs">
          {sites.length > 1 && (
            <Select size="xs" w={130} placeholder="All sites" clearable value={site} onChange={setSite}
                    data={sites.map(([id, code]) => ({ value: id, label: code }))} />
          )}
          <Select size="xs" w={200} placeholder="All chambers" clearable value={chamber} onChange={setChamber}
                  data={chambers.map(([code, label]) => ({ value: code, label: `${code} · ${label}` }))} />
          <SegmentedControl
            size="xs"
            value={state}
            onChange={(v) => setState(v as StateFilter)}
            data={[
              { value: 'ALL', label: 'All' },
              { value: 'OVERDUE', label: 'Overdue' },
              { value: 'DUE', label: 'Due' },
              { value: 'UPCOMING', label: 'Upcoming' },
            ]}
          />
        </Group>
      </Group>

      {overdue > 0 && (
        <Alert color="red" variant="light" mb="sm" py={8}>
          <Text size="sm">
            <b>{overdue} overdue {overdue === 1 ? 'pull' : 'pulls'}</b>: the pull window has passed. Pull and record
            them, or record the deviation on the study.
          </Text>
        </Alert>
      )}

      {view === 'week' ? (
        <DataGrid
          rows={pulls}
          columns={columns}
          rowId={(p) => p.timepointId}
          loading={calendar.isPending}
          emptyMessage={all.length === 0 ? 'No pulls this week.' : 'No pull matches the filters.'}
          onRowClick={open}
          onSelectionChange={canPull ? setSelected : undefined}
          selectable={(p) => p.unitsPlanned > 0}
        />
      ) : (
        <MonthView grid={grid} month={anchor} today={today} data={calendar.data} pulls={pulls} site={site} onOpen={open} />
      )}

      <PullModal
        targets={pulling.map(target)}
        today={pulling[0]?.siteToday}
        onClose={() => setPulling([])}
        onDone={() => setSelected([])}
      />
    </>
  );
}

const WEEKDAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

/** A month of pull days: weekends and site holidays shaded, overdue pulls in red (URS-SCH-005). */
function MonthView(props: {
  grid: string[][];
  month: string;
  today: string;
  data: PullCalendar | undefined;
  pulls: PullItem[];
  site: string | null;
  onOpen: (p: PullItem) => void;
}) {
  const { grid, month, today, data, pulls, site, onOpen } = props;
  const byDay = new Map<string, PullItem[]>();
  for (const p of pulls.filter((x) => x.state !== 'OVERDUE')) {
    byDay.set(p.pullDate, [...(byDay.get(p.pullDate) ?? []), p]);
  }
  const holidays = new Map<string, string[]>();
  for (const h of (data?.holidays ?? []).filter((x) => !site || x.siteId === site)) {
    holidays.set(h.date, [...(holidays.get(h.date) ?? []), h.siteCode]);
  }
  const overdue = pulls.filter((p) => p.state === 'OVERDUE');
  const monthPrefix = month.slice(0, 7);

  return (
    <Stack gap="sm">
      {overdue.length > 0 && (
        <Group gap={6}>
          <Text size="sm" c="red" fw={600}>
            Overdue:
          </Text>
          {overdue.map((p) => (
            <Badge key={p.timepointId} color="red" variant="light" style={{ cursor: 'pointer', textTransform: 'none' }}
                   onClick={() => onOpen(p)}>
              {p.studyCode} {p.label} · {shortDay(p.pullDate)}
            </Badge>
          ))}
        </Group>
      )}
      <SimpleGrid cols={7} spacing={4} verticalSpacing={4}>
        {WEEKDAYS.map((d) => (
          <Text key={d} size="xs" fw={600} c="dimmed" ta="center">
            {d}
          </Text>
        ))}
        {grid.flat().map((day) => {
          const items = byDay.get(day) ?? [];
          const holiday = holidays.get(day);
          const shaded = isWeekend(day) || holiday !== undefined;
          const outside = !day.startsWith(monthPrefix);
          return (
            <Paper
              key={day}
              withBorder
              radius="sm"
              p={6}
              mih={92}
              bg={shaded ? 'var(--mantine-color-default-hover)' : undefined}
              style={{
                opacity: outside ? 0.5 : 1,
                borderColor: day === today ? 'var(--mantine-color-arqIndigo-5)' : undefined,
                borderWidth: day === today ? 2 : undefined,
              }}
            >
              <Group justify="space-between" gap={4} wrap="nowrap" mb={4}>
                <Text size="xs" fw={day === today ? 700 : 500}>
                  {Number(day.slice(8))}
                </Text>
                {holiday && (
                  <Tooltip label={`Site holiday: ${holiday.join(', ')}`} withArrow>
                    <Text size="10px" c="dimmed" truncate>
                      Holiday
                    </Text>
                  </Tooltip>
                )}
              </Group>
              <Stack gap={2}>
                {items.slice(0, 3).map((p) => (
                  <UnstyledButton key={p.timepointId} onClick={() => onOpen(p)}>
                    <Box
                      px={4}
                      style={{
                        borderRadius: 4,
                        borderLeft: `3px solid var(--mantine-color-${STATE_COLORS[p.state] ?? 'gray'}-6)`,
                        background: 'var(--mantine-color-body)',
                      }}
                    >
                      <Text size="11px" truncate>
                        {p.studyCode} · {p.label} · {p.storageLocationCode}
                      </Text>
                    </Box>
                  </UnstyledButton>
                ))}
                {items.length > 3 && (
                  <Text size="10px" c="dimmed">
                    +{items.length - 3} more
                  </Text>
                )}
              </Stack>
            </Paper>
          );
        })}
      </SimpleGrid>
      {pulls.length === 0 && (
        <Text size="sm" c="dimmed" ta="center">
          No pulls this month.
        </Text>
      )}
    </Stack>
  );
}
