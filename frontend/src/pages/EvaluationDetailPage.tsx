import { useEffect, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams, useSearch } from '@tanstack/react-router';
import {
  Alert, Anchor, Badge, Button, Card, Code, Grid, Group, ScrollArea, Stack, Table, Text, TextInput, ThemeIcon, Title,
} from '@mantine/core';
import { evaluationKeys, evaluationsApi, type EvaluationDetails } from '../api/evaluations';
import { ApiError } from '../api/http';
import { RecordHistory } from '../audit/RecordHistory';
import { goToReauth } from '../auth/navigation';
import { useSession } from '../auth/SessionProvider';
import { formatInstant, label } from '../components/format';
import { IconChart, IconSignature } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { StatusBadge } from '../components/StatusBadge';
import { RegressionChart } from '../evaluation/RegressionChart';
import { evaluationView } from '../evaluation/view';
import { rememberPendingSignature, takeAnyPendingSignature } from '../signing/pendingSignature';

type Json = Record<string, unknown>;

/**
 * One evaluation (URS-EVA-005/006): the chart and key results, the input data exactly as sent to the engine with its
 * hash, the algorithm and version, and the signature. Nothing here can be changed; a different selection is a new
 * evaluation.
 */
export function EvaluationDetailPage() {
  const { evaluationId = '' } = useParams({ strict: false }) as { evaluationId?: string };
  const search = useSearch({ strict: false }) as { signing?: string };
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { can } = useSession();
  const details = useQuery({ queryKey: evaluationKeys.one(evaluationId), queryFn: () => evaluationsApi.get(evaluationId) });
  const d = details.data;
  const [comment, setComment] = useState('');

  const sign = useMutation({
    mutationFn: (p: { version: number; comment: string }) => evaluationsApi.sign(evaluationId, p.version, p.comment || undefined),
    onSuccess: (next: EvaluationDetails) => {
      queryClient.setQueryData(evaluationKeys.one(evaluationId), next);
      void queryClient.invalidateQueries({ queryKey: evaluationKeys.list });
      notifySuccess('Evaluation signed');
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
    void navigate({ to: '/evaluations/$evaluationId', params: { evaluationId }, search: {}, replace: true });
    const p = takeAnyPendingSignature();
    if (p && p.recordType === 'EVALUATION' && p.recordId === evaluationId) {
      sign.mutate({ version: p.expectedVersion, comment: p.comment });
    } else {
      notifyError(new ApiError(401, 'ARQ-AUTH-REAUTH', 'The signing request expired; sign again'));
    }
  }, [search.signing, evaluationId]);

  if (!d) {
    return details.isError ? <Alert color="red">{(details.error as Error).message}</Alert> : null;
  }
  const input = d.input as Json;
  const output = d.output as Json | null;
  const view = evaluationView(input, output);
  const extrapolation = output?.extrapolation as Json | undefined;
  const batches = (Array.isArray(input.batches) ? input.batches : []) as { id: string; points: { time: number; value: number }[] }[];
  const startSigning = () => {
    rememberPendingSignature({ recordType: 'EVALUATION', recordId: d.id, expectedVersion: d.version, comment: comment.trim(), createdAt: Date.now() });
    goToReauth('SIGN', `/evaluations/${d.id}?signing=1`, { recordType: 'EVALUATION', recordId: d.id, recordVersion: d.version });
  };

  return (
    <Stack>
      <Group justify="space-between" align="flex-start">
        <Group wrap="nowrap" align="flex-start">
          <ThemeIcon size={38} radius="md" variant="gradient" gradient={{ from: 'arqIndigo.8', to: 'teal.6', deg: 135 }}
                     className="arq-pop arq-draw arq-tile">
            <IconChart size={22} />
          </ThemeIcon>
          <Stack gap={2}>
            <Anchor size="xs" onClick={() => void navigate({ to: '/evaluations' })}>
              ← All evaluations
            </Anchor>
            <Group gap="sm">
              <Title order={2} fz={20} fw={650}>
                {d.title}
              </Title>
              <StatusBadge status={d.status} />
              <Badge variant="light" color={d.parityMode ? 'gray' : 'arqIndigo'}>
                {d.parityMode ? 'eSTAR parity' : 'ICH Q1E'}
              </Badge>
            </Group>
            <Text size="sm" c="dimmed">
              {d.productCode} {d.productName ? `· ${d.productName}` : ''} · {d.testName} · {d.conditionCode} · lots{' '}
              {d.studies.map((s) => s.lotNumber).join(', ')}
            </Text>
          </Stack>
        </Group>
      </Group>

      {d.status === 'FAILED' && (
        <Alert color="red" title="The engine did not evaluate this data">
          <Stack gap={4}>
            {(d.errors ?? []).map((e, i) => (
              <Text key={i} size="sm">
                {e.message} {e.field ? <Code>{e.field}</Code> : null}
              </Text>
            ))}
          </Stack>
        </Alert>
      )}

      <Grid>
        <Grid.Col span={{ base: 12, md: 8 }}>
          <Stack>
            <Card withBorder radius="md">
              <RegressionChart
                series={view.series}
                lowerLimit={view.lowerLimit}
                upperLimit={view.upperLimit}
                shelfLife={view.proposedShelfLife}
                unit={typeof input.unit === 'string' ? input.unit : null}
              />
            </Card>
            <Card withBorder radius="md">
              <Title order={5} mb="xs">
                Input data (as sent to the engine)
              </Title>
              <ScrollArea.Autosize mah={320}>
                <Table striped withTableBorder fz="sm">
                  <Table.Thead>
                    <Table.Tr>
                      <Table.Th>Batch</Table.Th>
                      <Table.Th>Time (months)</Table.Th>
                      <Table.Th>Result</Table.Th>
                    </Table.Tr>
                  </Table.Thead>
                  <Table.Tbody>
                    {batches.flatMap((b) =>
                      b.points.map((p, i) => (
                        <Table.Tr key={`${b.id}-${i}`}>
                          <Table.Td>{b.id}</Table.Td>
                          <Table.Td>{p.time}</Table.Td>
                          <Table.Td>{p.value}</Table.Td>
                        </Table.Tr>
                      )),
                    )}
                  </Table.Tbody>
                </Table>
              </ScrollArea.Autosize>
            </Card>
            {can('audit.view') && <RecordHistory recordIds={[d.id]} revision={d.version} />}
          </Stack>
        </Grid.Col>
        <Grid.Col span={{ base: 12, md: 4 }}>
          <Stack>
            <Card withBorder radius="md">
              <Title order={5} mb="xs">
                Results
              </Title>
              {view.facts.length === 0 ? (
                <Text size="sm" c="dimmed">
                  No results.
                </Text>
              ) : (
                <Stack gap={6}>
                  {view.facts.map((f) => (
                    <Group key={f.label} justify="space-between" wrap="nowrap" gap="sm">
                      <Text size="sm" c="dimmed">
                        {f.label}
                      </Text>
                      <Text size="sm" fw={600} ta="right">
                        {f.value}
                      </Text>
                    </Group>
                  ))}
                </Stack>
              )}
              {typeof extrapolation?.text === 'string' && (
                <Text size="xs" c="dimmed" mt="sm">
                  {extrapolation.text}
                </Text>
              )}
            </Card>
            <Card withBorder radius="md">
              <Title order={5} mb="xs">
                Record
              </Title>
              <Stack gap={4}>
                <Text size="sm">
                  Algorithm <Code>{d.algorithm}@{d.algorithmVersion}</Code>
                </Text>
                <Text size="sm">
                  Run by <b>{d.createdBy}</b> on {formatInstant(d.createdAt)}
                </Text>
                <Text size="xs" c="dimmed" style={{ wordBreak: 'break-all' }}>
                  Input SHA-256 {d.inputHash}
                </Text>
                {d.outputHash && (
                  <Text size="xs" c="dimmed" style={{ wordBreak: 'break-all' }}>
                    Output SHA-256 {d.outputHash}
                  </Text>
                )}
              </Stack>
            </Card>
            <Card withBorder radius="md">
              <Group gap="xs" mb="xs">
                <ThemeIcon size={28} radius="md" variant="light" color="teal">
                  <IconSignature />
                </ThemeIcon>
                <Title order={5}>Electronic signature</Title>
              </Group>
              {d.signatures.length === 0 ? (
                <Text size="sm" c="dimmed">
                  {d.status === 'COMPLETED' ? 'Not signed yet. Someone other than who ran it signs.' : 'Not signed.'}
                </Text>
              ) : (
                <Stack gap="xs">
                  {d.signatures.map((x) => (
                    <Group key={x.id} justify="space-between" wrap="nowrap">
                      <Text size="sm">
                        {label(x.meaning)} by <b>{x.signerName}</b> on {formatInstant(x.signedAt)}
                        {x.comment ? ` — “${x.comment}”` : ''}
                      </Text>
                      <StatusBadge status={x.status} />
                    </Group>
                  ))}
                </Stack>
              )}
              {d.canSign && (
                <Stack gap="xs" mt="sm">
                  <TextInput size="xs" placeholder="Comment with the signature (optional)" value={comment}
                             onChange={(e) => setComment(e.currentTarget.value)} />
                  <Button color="green" loading={sign.isPending} onClick={startSigning}>
                    Approve and sign
                  </Button>
                  <Text size="xs" c="dimmed">
                    Signing asks for your password again; the signature covers this input and output (both hashes).
                  </Text>
                </Stack>
              )}
            </Card>
          </Stack>
        </Grid.Col>
      </Grid>
    </Stack>
  );
}
