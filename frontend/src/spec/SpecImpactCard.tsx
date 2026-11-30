import { useQuery } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Alert, Anchor, Badge, Card, Group, Skeleton, Stack, Table, Text, ThemeIcon, Title } from '@mantine/core';
import { studiesApi } from '../api/studies';
import type { ChangeDirection, SpecImpact } from '../api/types';
import { label } from '../components/format';
import { IconStudy } from '../components/icons';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../scheduling/pullDates';

const DIRECTION: Record<ChangeDirection, { color: string; text: string }> = {
  TIGHTER: { color: 'orange', text: 'tighter' },
  WIDER: { color: 'teal', text: 'wider' },
  CHANGED: { color: 'gray', text: 'changed' },
};

const FIELD: Record<string, string> = {
  lowerLimit: 'lower limit',
  upperLimit: 'upper limit',
  textLimit: 'text limit',
  alertLower: 'alert lower',
  alertUpper: 'alert upper',
  unitCode: 'unit',
  decimals: 'decimals',
  replicates: 'replicates',
  resultsFormat: 'results format',
  varianceLowerPct: 'OOT fall %',
  varianceUpperPct: 'OOT rise %',
  replicateLower: 'replicate lower',
  replicateUpper: 'replicate upper',
};

/** "lower limit 95 → 97", "upper limit none → 0.2" */
function fieldText(f: SpecImpact['changes'][number]['fields'][number]): string {
  return `${FIELD[f.field] ?? f.field} ${f.before ?? 'none'} → ${f.after ?? 'none'}`;
}

/**
 * What approving this specification version would affect (URS-MD-005): how it differs from the effective version
 * and which studies use the specification. A preview: it changes nothing.
 */
export function SpecImpactCard({ versionId, revision }: { versionId: string; revision: number }) {
  const navigate = useNavigate();
  const impact = useQuery({ queryKey: ['spec-impact', versionId, revision], queryFn: () => studiesApi.specImpact(versionId) });
  const i = impact.data;
  const logInAgain = i?.studies.filter((s) => s.consequence === 'LOG_IN_AGAIN').length ?? 0;
  const running = i?.studies.filter((s) => s.consequence === 'KEEPS_ITS_VERSION').length ?? 0;

  return (
    <Card withBorder radius="md" className="arq-fade-in">
      <Group gap="xs" mb="sm">
        <ThemeIcon size={28} radius="md" variant="light" color="orange">
          <IconStudy />
        </ThemeIcon>
        <div>
          <Title order={5}>Impact of approving this version</Title>
          <Text size="xs" c="dimmed">
            A preview for the author and the approver; it changes nothing.
          </Text>
        </div>
      </Group>
      {impact.isError ? (
        <Alert color="red">{impact.error.message}</Alert>
      ) : !i ? (
        <Skeleton h={100} />
      ) : (
        <Stack gap="md">
          <div>
            <Text size="sm" fw={600} mb={4}>
              {i.comparedWithVersionNo ? `Compared with the effective version v${i.comparedWithVersionNo}` : 'No effective version to compare with'}
            </Text>
            {i.comparedWithVersionNo && i.changes.length === 0 ? (
              <Text size="sm" c="dimmed">
                The tests and limits are the same.
              </Text>
            ) : (
              <Stack gap={4}>
                {i.changes.map((c) => (
                  <Group key={c.testCode} gap="xs" wrap="nowrap" align="flex-start">
                    <Badge size="sm" variant="light" color={DIRECTION[c.direction].color} w={78}>
                      {c.kind === 'CHANGED' ? DIRECTION[c.direction].text : label(c.kind)}
                    </Badge>
                    <Text size="sm">
                      <b>{c.testCode}</b> {c.testName}
                      {c.fields.length > 0 && (
                        <Text span c="dimmed">
                          {': '}
                          {c.fields.map(fieldText).join('; ')}
                        </Text>
                      )}
                    </Text>
                  </Group>
                ))}
              </Stack>
            )}
          </div>

          <div>
            <Text size="sm" fw={600} mb={4}>
              Studies of this specification
            </Text>
            {!i.studiesVisible ? (
              <Text size="sm" c="dimmed">
                You can't see the studies of this site.
              </Text>
            ) : i.studies.length === 0 ? (
              <Text size="sm" c="dimmed">
                No running or planned study uses this specification.
              </Text>
            ) : (
              <>
                <Text size="xs" c="dimmed" mb={6}>
                  {running > 0 && `${running} approved ${running === 1 ? 'study keeps' : 'studies keep'} the version ${running === 1 ? 'it uses' : 'they use'}; moving them comes with results. `}
                  {logInAgain > 0 &&
                    `${logInAgain} draft or in-review ${logInAgain === 1 ? 'study' : 'studies'} can't be approved on a superseded version and will need to be logged in again.`}
                </Text>
                <Table verticalSpacing={4} striped>
                  <Table.Thead>
                    <Table.Tr>
                      <Table.Th>Study</Table.Th>
                      <Table.Th>Lot</Table.Th>
                      <Table.Th>Uses</Table.Th>
                      <Table.Th>Next pull</Table.Th>
                      <Table.Th>Status</Table.Th>
                      <Table.Th>After approval</Table.Th>
                    </Table.Tr>
                  </Table.Thead>
                  <Table.Tbody>
                    {i.studies.map((s) => (
                      <Table.Tr key={s.id}>
                        <Table.Td>
                          <Anchor size="sm" onClick={() => void navigate({ to: '/studies/$studyId', params: { studyId: s.id } })}>
                            {s.studyCode}
                          </Anchor>
                        </Table.Td>
                        <Table.Td>{s.lotNumber}</Table.Td>
                        <Table.Td>v{s.specVersionNo}</Table.Td>
                        <Table.Td>{s.nextPullDate ? formatDay(s.nextPullDate) : '—'}</Table.Td>
                        <Table.Td>
                          <StatusBadge status={s.status} />
                        </Table.Td>
                        <Table.Td>
                          <Text size="xs" c={s.consequence === 'LOG_IN_AGAIN' ? 'orange' : 'dimmed'}>
                            {s.consequence === 'LOG_IN_AGAIN' ? 'log in again' : 'keeps its version'}
                          </Text>
                        </Table.Td>
                      </Table.Tr>
                    ))}
                  </Table.Tbody>
                </Table>
              </>
            )}
          </div>

          <Text size="xs" c="dimmed">
            Results that would fail the new limits are shown here once results are recorded (S4).
          </Text>
        </Stack>
      )}
    </Card>
  );
}
