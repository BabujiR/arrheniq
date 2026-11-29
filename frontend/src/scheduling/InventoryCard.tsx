import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Alert, Anchor, Button, Card, Center, Group, Loader, SimpleGrid, Stack, Table, Text, ThemeIcon, Title, Tooltip } from '@mantine/core';
import { studiesApi, studyKeys } from '../api/studies';
import type { InventoryEntryType, StudyInventory } from '../api/types';
import { useSession } from '../auth/SessionProvider';
import { goToReauth } from '../auth/navigation';
import { formatInstant } from '../components/format';
import { notifyError, notifySuccess } from '../components/notify';
import { ReasonModal } from '../components/ReasonModal';
import { IconArchive } from '../components/icons';
import { rememberPendingSignature } from '../signing/pendingSignature';
import { DestroyModal } from './DestroyModal';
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
export function InventoryCard({
  studyId,
  studyCode,
  studyVersion,
  studyStatus,
  canReverse,
  canDestroy,
}: {
  studyId: string;
  studyCode: string;
  studyVersion: number;
  studyStatus: string;
  canReverse: boolean;
  canDestroy: boolean;
}) {
  const queryClient = useQueryClient();
  const { me } = useSession();
  const [destroying, setDestroying] = useState(false);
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
  const running = studyStatus === 'APPROVED';
  const maxDestroy = !data ? 0 : running ? Math.max(0, data.balance.remaining - data.balance.stillNeeded) : data.balance.remaining;
  const destroyHint = !data
    ? ''
    : running
      ? `The study is running: only units no open time point needs can be destroyed (${data.balance.remaining} left, ${data.balance.stillNeeded} still planned).`
      : `The study is ${studyStatus.toLowerCase()}: all ${data.balance.remaining} units left can be destroyed.`;
  const signAsWitness = (entryId: string) => {
    rememberPendingSignature({
      recordType: 'INVENTORY_ENTRY',
      recordId: entryId,
      expectedVersion: 0,
      comment: '',
      action: 'WITNESS',
      payload: { studyId },
      createdAt: Date.now(),
    });
    goToReauth('SIGN', `/studies/${studyId}?signing=1`, { recordType: 'INVENTORY_ENTRY', recordId: entryId, recordVersion: 0 });
  };

  return (
    <Card withBorder radius="md" className="arq-fade-in">
      <Group justify="space-between" align="flex-start" wrap="nowrap" mb="sm">
        <Group gap="xs" wrap="nowrap" style={{ minWidth: 0 }}>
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
        {canDestroy && data && data.balance.remaining > 0 && (
          <Button size="xs" variant="light" color="red" style={{ flexShrink: 0 }} onClick={() => setDestroying(true)}>
            Record destruction
          </Button>
        )}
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
          <Ledger data={data} studyId={studyId} myUserId={me.userId} onReverse={canReverse ? setReversing : undefined}
                  onWitness={signAsWitness} />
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
      <DestroyModal opened={destroying} studyId={studyId} studyCode={studyCode} studyVersion={studyVersion}
                    maxUnits={maxDestroy} hint={destroyHint} onClose={() => setDestroying(false)} />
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

function Ledger({
  data,
  studyId,
  myUserId,
  onReverse,
  onWitness,
}: {
  data: StudyInventory;
  studyId: string;
  myUserId: string;
  onReverse?: (e: Entry) => void;
  onWitness: (entryId: string) => void;
}) {
  const navigate = useNavigate();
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
              {e.type === 'DESTROY' && (
                <Anchor size="xs"
                        onClick={() => void navigate({ to: '/studies/$studyId/destruction/$entryId',
                          params: { studyId, entryId: e.id } })}>
                  Destruction form
                </Anchor>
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
              {e.performerSignature && (
                <Text size="xs" c="teal">
                  signed {formatInstant(e.performerSignature.signedAt)}
                </Text>
              )}
              {e.witness && (
                <Text size="xs" c={e.witnessSignature ? 'teal' : 'orange'}>
                  witness {e.witness}
                  {e.witnessSignature ? `, signed ${formatInstant(e.witnessSignature.signedAt)}` : ', signature outstanding'}
                </Text>
              )}
              {e.type === 'DESTROY' && !e.witnessSignature && !e.reversedBy && e.witnessUserId === myUserId && (
                <Button size="compact-xs" variant="light" mt={4} onClick={() => onWitness(e.id)}>
                  Sign as witness
                </Button>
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
