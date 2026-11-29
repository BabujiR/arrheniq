import { useQuery } from '@tanstack/react-query';
import { useNavigate, useParams } from '@tanstack/react-router';
import { Alert, Anchor, Badge, Button, Center, Divider, Group, Loader, Paper, SimpleGrid, Stack, Table, Text, Title } from '@mantine/core';
import { studiesApi, studyKeys } from '../api/studies';
import { useSession } from '../auth/SessionProvider';
import { formatInstant } from '../components/format';
import { formatDay } from '../scheduling/pullDates';

/** Hides the menu and header when printing, so the form prints on its own. */
const PRINT_CSS = `@media print {
  .mantine-AppShell-navbar, .mantine-AppShell-header, .arq-no-print { display: none !important; }
  .mantine-AppShell-main { padding: 0 !important; }
}`;

/**
 * The destruction form (URS-INV-006, eSTAR "Destruction Form"): the study, the units, date and method, and the
 * two electronic signatures with printed name, date and time and meaning (Part 11 §11.50). Printable; the record
 * behind it is the ledger entry and its signatures, which never change.
 */
export function DestructionFormPage() {
  const { studyId, entryId } = useParams({ strict: false }) as { studyId: string; entryId: string };
  const { me } = useSession();
  const navigate = useNavigate();
  const details = useQuery({ queryKey: studyKeys.study(studyId), queryFn: () => studiesApi.get(studyId) });
  const inventory = useQuery({ queryKey: studyKeys.inventory(studyId), queryFn: () => studiesApi.inventory(studyId) });

  if (details.isPending || inventory.isPending) {
    return (
      <Center h={300}>
        <Loader />
      </Center>
    );
  }
  const d = details.data;
  const entry = inventory.data?.entries.find((e) => e.id === entryId && e.type === 'DESTROY');
  if (!d || !entry) {
    return <Alert color="red" title="Destruction not available">This destruction does not exist or is not visible to you.</Alert>;
  }
  const s = d.study;
  const unit = inventory.data?.fillUnitCode ? ` ${inventory.data.fillUnitCode.toLowerCase()}` : '';
  const site = me.sites.find((x) => x.id === s.siteId);

  return (
    <Stack maw={820}>
      <style>{PRINT_CSS}</style>
      <Group justify="space-between" className="arq-no-print">
        <Anchor size="sm" onClick={() => void navigate({ to: '/studies/$studyId', params: { studyId } })}>
          ← Study {s.studyCode}
        </Anchor>
        <Button variant="default" onClick={() => window.print()}>
          Print
        </Button>
      </Group>

      <Paper withBorder p="xl" radius="md">
        <Stack gap="md">
          <Group justify="space-between" align="flex-start">
            <div>
              <Title order={3}>Destruction of stability samples</Title>
              <Text size="sm" c="dimmed">
                {me.tenant}
                {site ? ` · ${site.name}` : ''}
              </Text>
            </div>
            {entry.reversedBy ? (
              <Badge color="red" size="lg" variant="light">
                Reversed
              </Badge>
            ) : entry.witnessSignature ? (
              <Badge color="teal" size="lg" variant="light">
                Complete
              </Badge>
            ) : (
              <Badge color="orange" size="lg" variant="light">
                Witness signature outstanding
              </Badge>
            )}
          </Group>
          <Divider />
          <SimpleGrid cols={2} spacing="sm">
            <Field name="Study" value={`${s.studyCode} · lot ${s.lotNumber}`} />
            <Field name="Product" value={`${s.productCode} · ${s.productName}`} />
            <Field name="Condition" value={s.conditionLabel} />
            <Field name="Storage location" value={d.storageLocationLabel} />
            <Field name="Units destroyed" value={`${Math.abs(entry.quantity)}${unit}`} />
            <Field name="Destroyed on" value={formatDay(entry.performedOn)} />
            <Field name="Method" value={entry.method ?? '—'} />
            <Field name="Comment" value={entry.comment ?? '—'} />
          </SimpleGrid>
          <Divider label="Electronic signatures" labelPosition="left" />
          <Table withTableBorder>
            <Table.Thead>
              <Table.Tr>
                <Table.Th>Meaning</Table.Th>
                <Table.Th>Printed name</Table.Th>
                <Table.Th>Signed (date and time)</Table.Th>
              </Table.Tr>
            </Table.Thead>
            <Table.Tbody>
              <Table.Tr>
                <Table.Td>Destruction (destroyed by)</Table.Td>
                <Table.Td>{entry.performerSignature?.name ?? entry.performedBy}</Table.Td>
                <Table.Td>{entry.performerSignature ? formatInstant(entry.performerSignature.signedAt) : '—'}</Table.Td>
              </Table.Tr>
              <Table.Tr>
                <Table.Td>Witnessed</Table.Td>
                <Table.Td>{entry.witnessSignature?.name ?? entry.witness ?? '—'}</Table.Td>
                <Table.Td>{entry.witnessSignature ? formatInstant(entry.witnessSignature.signedAt) : 'not signed yet'}</Table.Td>
              </Table.Tr>
            </Table.Tbody>
          </Table>
          <Text size="xs" c="dimmed">
            Recorded {formatInstant(entry.recordedAt)} in ArrheniQ. The signatures are electronic signatures under 21 CFR
            Part 11, each given with the signer&apos;s password; the record and its audit trail can&apos;t be changed.
            {entry.reversedBy ? ' This destruction was reversed; see the study ledger for the reversal and its reason.' : ''}
          </Text>
        </Stack>
      </Paper>
    </Stack>
  );
}

function Field({ name, value }: { name: string; value: string }) {
  return (
    <div>
      <Text size="xs" c="dimmed">
        {name}
      </Text>
      <Text size="sm">{value}</Text>
    </div>
  );
}
