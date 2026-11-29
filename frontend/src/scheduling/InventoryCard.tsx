import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Button, Card, Center, Group, Loader, SimpleGrid, Stack, Table, Text, ThemeIcon, Title, Tooltip } from '@mantine/core';
import { studiesApi, studyKeys } from '../api/studies';
import type { InventoryEntryType, StudyInventory } from '../api/types';
import { formatInstant } from '../components/format';
import { notifyError, notifySuccess } from '../components/notify';
import { ReasonModal } from '../components/ReasonModal';
import { IconArchive } from '../components/icons';
import { formatDay } from './pullDates';

const TYPE_LABELS: Record<InventoryEntryType, string> = {
  PLACE: 'Placed on stability',
  PULL: 'Pulled',
  EXTRA_PULL: 'Extra pull (reserve)',
  DESTROY: 'Destroyed',
  REVERSAL: 'Reversal',
  ADJUST: 'Adjustment (migrated)',
  TRANSFER_TO_RESERVE: 'Moved to reserve (migrated)',
};

/** "+31", "−4" */
function signed(n: number): string {
  return n > 0 ? `+${n}` : `−${Math.abs(n)}`;
}

/**
 * A study's units (URS-INV-001): what was placed, what came out and what's left, and the ledger behind it. The
 * ledger is never changed: a mistake is undone by a reversal entry that stays next to the original (URS-INV-005).
 */
export function InventoryCard({ studyId, canReverse }: { studyId: string; canReverse: boolean }) {
  const queryClient = useQueryClient();
  const inventory = useQuery({ queryKey: studyKeys.inventory(studyId), queryFn: () => studiesApi.inventory(studyId) });
  const [reversing, setReversing] = useState<Entry | null>(null);
  const reverse = useMutation({
    mutationFn: ({ entry, reason }: { entry: Entry; reason: string }) => studiesApi.reverseEntry(entry.id, reason),
    onSuccess: (next, { entry }) => {
      queryClient.setQueryData(studyKeys.inventory(studyId), next);
      // a reversed pull puts its time point back on the schedule and the work list
      void queryClient.invalidateQueries({ queryKey: studyKeys.schedule(studyId) });
      void queryClient.invalidateQueries({ queryKey: studyKeys.all });
      void queryClient.invalidateQueries({ queryKey: ['pulls'] });
      void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
      setReversing(null);
      notifySuccess(`${TYPE_LABELS[entry.type]}${entry.timepointLabel ? ` (${entry.timepointLabel})` : ''} reversed`);
    },
    onError: notifyError,
  });
  const data = inventory.data;
  const unit = data?.fillUnitCode ? ` ${data.fillUnitCode.toLowerCase()}` : '';

  return (
    <Card withBorder radius="md" className="arq-fade-in">
      <Group gap="xs" wrap="nowrap" mb="sm">
        <ThemeIcon size={28} radius="md" variant="light" color="grape" style={{ flexShrink: 0 }}>
          <IconArchive />
        </ThemeIcon>
        <div>
          <Title order={5}>Inventory</Title>
          <Text size="xs" c="dimmed">
            Every unit movement is a ledger entry; entries are never changed, a mistake is reversed.
          </Text>
        </div>
      </Group>

      {!data ? (
        <Center py="md">
          <Loader size="sm" />
        </Center>
      ) : data.entries.length === 0 ? (
        <Text size="sm" c="dimmed">
          No units recorded. Units are placed when the study is approved; studies approved before inventory tracking
          (S3.1) have none.
        </Text>
      ) : (
        <Stack gap="md">
          <Balances data={data} unit={unit} />
          {data.balance.shortfall > 0 && (
            <Alert color="orange" variant="light" py={8}>
              <Text size="sm">
                The time points still to be pulled need {data.balance.stillNeeded}
                {unit}, but only {data.balance.remaining - data.balance.reserveAvailable} are left for testing:{' '}
                <b>
                  {data.balance.shortfall}
                  {unit} short
                </b>
                . Place more units or plan extra pulls from the reserve.
              </Text>
            </Alert>
          )}
          <Ledger data={data} onReverse={canReverse ? setReversing : undefined} />
        </Stack>
      )}
      <ReasonModal
        opened={reversing !== null}
        title={`Reverse: ${reversing ? TYPE_LABELS[reversing.type] : ''}${reversing?.timepointLabel ? ` (${reversing.timepointLabel})` : ''}`}
        description={
          reversing?.type === 'PULL'
            ? 'A reversal entry gives the units back; the original pull stays in the ledger. The time point goes back to scheduled and can be pulled again.'
            : 'A reversal entry gives the units back; the original entry stays in the ledger.'
        }
        confirmLabel="Reverse"
        busy={reverse.isPending}
        onCancel={() => setReversing(null)}
        onConfirm={(reason) => reversing && reverse.mutate({ entry: reversing, reason })}
      />
    </Card>
  );
}

function Balances({ data, unit }: { data: StudyInventory; unit: string }) {
  const b = data.balance;
  const items: { label: string; value: number; hint: string; color?: string }[] = [
    { label: 'Placed', value: b.placed, hint: 'Units placed on stability: for testing + reserve' },
    { label: 'Pulled', value: b.pulled, hint: 'Pulled for scheduled time points (after reversals)' },
    { label: 'Extra pulled', value: b.extraPulled, hint: 'Taken from the reserve' },
    { label: 'Destroyed', value: b.destroyed, hint: 'Recorded as destroyed' },
    { label: 'Remaining', value: b.remaining, hint: 'Placed − pulled − extra pulled − destroyed', color: 'arqIndigo' },
    { label: 'Reserve left', value: b.reserveAvailable, hint: `Reserve of ${b.reserveUnits}${unit}, less extra pulls` },
  ];
  return (
    <SimpleGrid cols={{ base: 3, sm: 6 }} spacing="xs">
      {items.map((i) => (
        <Tooltip key={i.label} label={i.hint} withArrow>
          <div>
            <Text fz={20} fw={700} c={i.color} lh={1.2}>
              {i.value}
            </Text>
            <Text size="xs" c="dimmed">
              {i.label}
            </Text>
          </div>
        </Tooltip>
      ))}
    </SimpleGrid>
  );
}

type Entry = StudyInventory['entries'][number];
const REVERSIBLE: InventoryEntryType[] = ['PULL', 'EXTRA_PULL', 'DESTROY'];

function Ledger({ data, onReverse }: { data: StudyInventory; onReverse?: (e: Entry) => void }) {
  return (
    <Table verticalSpacing={4} striped>
      <Table.Thead>
        <Table.Tr>
          <Table.Th>Date</Table.Th>
          <Table.Th>Movement</Table.Th>
          <Table.Th>Time point</Table.Th>
          <Table.Th ta="right">Units</Table.Th>
          <Table.Th>By</Table.Th>
          <Table.Th>Comment</Table.Th>
          {onReverse && <Table.Th />}
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {data.entries.map((e) => (
          <Table.Tr key={e.id} style={e.reversedBy ? { opacity: 0.6 } : undefined}>
            <Table.Td>
              <Text size="sm">{formatDay(e.performedOn)}</Text>
              <Text size="xs" c="dimmed">
                recorded {formatInstant(e.recordedAt)}
              </Text>
            </Table.Td>
            <Table.Td>
              <Text size="sm" td={e.reversedBy ? 'line-through' : undefined}>
                {TYPE_LABELS[e.type]}
              </Text>
              {e.reversedBy && (
                <Text size="xs" c="dimmed">
                  reversed
                </Text>
              )}
            </Table.Td>
            <Table.Td>{e.timepointLabel ?? '—'}</Table.Td>
            <Table.Td ta="right">
              <Text size="sm" fw={600} c={e.quantity > 0 ? 'teal' : undefined}>
                {signed(e.quantity)}
              </Text>
            </Table.Td>
            <Table.Td>
              <Text size="sm">{e.performedBy}</Text>
              {e.witness && (
                <Text size="xs" c="dimmed">
                  witness {e.witness}
                </Text>
              )}
            </Table.Td>
            <Table.Td>
              <Text size="sm" lineClamp={2}>
                {[e.comment, e.method, e.scannedLabel && `scanned ${e.scannedLabel}`].filter(Boolean).join(' · ') || '—'}
              </Text>
            </Table.Td>
            {onReverse && (
              <Table.Td>
                {REVERSIBLE.includes(e.type) && !e.reversedBy && (
                  <Button size="compact-xs" variant="subtle" color="red" onClick={() => onReverse(e)}>
                    Reverse
                  </Button>
                )}
              </Table.Td>
            )}
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  );
}
