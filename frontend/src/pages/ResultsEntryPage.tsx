import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from '@tanstack/react-router';
import { Alert, Anchor, Badge, Button, Card, Center, Group, Loader, Stack, Table, Text, TextInput, Tooltip } from '@mantine/core';
import { ApiError } from '../api/http';
import { resultKeys, resultsApi, type TestResult, type TimepointResults } from '../api/results';
import { studyKeys } from '../api/studies';
import { testingKeys } from '../api/testing';
import { toFormErrors } from '../components/formErrors';
import { formatInstant } from '../components/format';
import { IconTest } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { PageHeader } from '../components/PageHeader';
import { ReasonModal } from '../components/ReasonModal';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../scheduling/pullDates';

function limits(r: TestResult): string {
  if (r.format === 'TEXT') {
    return r.textLimit ?? '—';
  }
  const unit = r.unit ? ` ${r.unit}` : '';
  if (r.lowerLimit !== null && r.upperLimit !== null) {
    return `${r.lowerLimit} – ${r.upperLimit}${unit}`;
  }
  if (r.lowerLimit !== null) {
    return `≥ ${r.lowerLimit}${unit}`;
  }
  if (r.upperLimit !== null) {
    return `≤ ${r.upperLimit}${unit}`;
  }
  return 'report only';
}

/**
 * Results entry for one time point in testing (URS-RES-002/003/004): per test the replicates (numbers, or
 * qualifiers such as <LOQ, ND, <0.05), test date and reference; the server calculates the reportable result,
 * rounded to the specification's decimals. Save as often as needed, then submit for review; a test that wasn't
 * performed is recorded with a reason.
 */
export function ResultsEntryPage() {
  const { timepointId } = useParams({ strict: false }) as { timepointId: string };
  const navigate = useNavigate();
  const data = useQuery({ queryKey: resultKeys.timepoint(timepointId), queryFn: () => resultsApi.timepoint(timepointId) });
  const d = data.data;

  if (data.isPending) {
    return (
      <Center h={300}>
        <Loader />
      </Center>
    );
  }
  if (!d) {
    return <Alert color="red" title="Not available">{data.error?.message}</Alert>;
  }
  const submitted = d.results.filter((r) => !['PLANNED', 'IN_PROGRESS'].includes(r.status)).length;

  return (
    <Stack>
      <PageHeader
        icon={<IconTest size={24} />}
        title={`Results · ${d.studyCode} · ${d.label}`}
        description={
          <>
            <Anchor size="sm" onClick={() => void navigate({ to: '/studies/$studyId', params: { studyId: d.studyId } })}>
              {d.productCode} lot {d.lotNumber}
            </Anchor>
            {` · ${d.conditionLabel} · pulled ${d.pulledOn ? formatDay(d.pulledOn) : '—'}`}
            {d.testingStartedOn ? ` · testing since ${formatDay(d.testingStartedOn)}` : ''}
          </>
        }
        actions={
          <Group gap="xs">
            <StatusBadge status={d.status} />
            <Badge variant="light" color="gray">
              {submitted} / {d.results.length} submitted
            </Badge>
          </Group>
        }
      />
      {!d.editable && (
        <Alert color="gray" variant="light" py={8}>
          {d.status === 'PULLED'
            ? 'Testing hasn’t started for this time point: start it on the Testing page.'
            : 'Read only: results are entered for time points in testing, by users who enter results at the site.'}
        </Alert>
      )}
      {d.results.length === 0 && <Text c="dimmed">No tests are planned for this time point.</Text>}
      {d.results.map((r) => (
        <ResultCard key={r.id} timepoint={d} result={r} />
      ))}
    </Stack>
  );
}

function ResultCard({ timepoint, result: r }: { timepoint: TimepointResults; result: TestResult }) {
  const queryClient = useQueryClient();
  const editable = timepoint.editable && (r.status === 'PLANNED' || r.status === 'IN_PROGRESS');
  const [values, setValues] = useState<string[]>([]);
  const [testDate, setTestDate] = useState('');
  const [reference, setReference] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [notTesting, setNotTesting] = useState(false);

  useEffect(() => {
    setValues(Array.from({ length: r.replicatesRequired }, (_, i) => r.replicates.find((x) => x.no === i + 1)?.raw ?? ''));
    setTestDate(r.testDate ?? timepoint.siteToday);
    setReference(r.reference ?? '');
    setErrors({});
  }, [r.id, r.version]);

  const done = (next: TimepointResults, message?: string) => {
    queryClient.setQueryData(resultKeys.timepoint(timepoint.timepointId), next);
    void queryClient.invalidateQueries({ queryKey: testingKeys.worklist });
    void queryClient.invalidateQueries({ queryKey: studyKeys.all });
    void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
    if (message) {
      notifySuccess(message);
    }
  };
  const failed = (error: Error) => {
    if (error instanceof ApiError && error.status === 400) {
      setErrors(toFormErrors(error.errors));
    }
    notifyError(error);
  };
  const save = useMutation({
    mutationFn: () =>
      resultsApi.save(r.id, { expectedVersion: r.version, replicates: values, testDate: testDate || undefined, reference: reference || undefined }),
    onSuccess: (next) => {
      setErrors({});
      done(next, `${r.testName} saved`);
    },
    onError: failed,
  });
  const submit = useMutation({
    mutationFn: async () => {
      // save what is on screen first, then submit the saved version
      const saved = await resultsApi.save(r.id, {
        expectedVersion: r.version,
        replicates: values,
        testDate: testDate || undefined,
        reference: reference || undefined,
      });
      const now = saved.results.find((x) => x.id === r.id);
      return resultsApi.submit(r.id, now ? now.version : r.version + 1);
    },
    onSuccess: (next) => done(next, `${r.testName} submitted for review`),
    onError: failed,
  });
  const notTested = useMutation({
    mutationFn: (reason: string) => resultsApi.notTested(r.id, r.version, reason),
    onSuccess: (next) => {
      setNotTesting(false);
      done(next, `${r.testName} recorded as not tested`);
    },
    onError: failed,
  });

  return (
    <Card withBorder radius="md">
      <Group justify="space-between" align="flex-start" mb="xs" wrap="nowrap">
        <div>
          <Text fw={600}>{r.testName}</Text>
          <Text size="xs" c="dimmed">
            Specification {limits(r)}
            {r.format === 'NUMERIC' ? ` · ${r.replicatesRequired} ${r.replicatesRequired === 1 ? 'replicate' : 'replicates'}` : ''}
            {r.decimals !== null ? ` · ${r.decimals} decimals` : ''}
          </Text>
        </div>
        <StatusBadge status={r.status} />
      </Group>

      <Table withRowBorders={false} verticalSpacing={4}>
        <Table.Tbody>
          <Table.Tr>
            <Table.Td w={140}>
              <Text size="sm" c="dimmed">
                {r.format === 'TEXT' ? 'Result' : 'Replicates'}
              </Text>
            </Table.Td>
            <Table.Td>
              <Group gap="xs" wrap="wrap">
                {values.map((v, i) => (
                  <TextInput
                    key={i}
                    size="xs"
                    w={r.format === 'TEXT' ? 260 : 110}
                    placeholder={`#${i + 1}`}
                    value={v}
                    disabled={!editable}
                    error={errors[`replicates[${i}]`]}
                    onChange={(e) => {
                      const next = [...values];
                      next[i] = e.currentTarget.value;
                      setValues(next);
                    }}
                  />
                ))}
              </Group>
              {editable && r.format === 'NUMERIC' && (
                <Text size="xs" c="dimmed" mt={4}>
                  Numbers (negative allowed), or &lt;LOQ, &lt;LOD, ND, NT, NA, &lt;0.05, &gt;100
                </Text>
              )}
              {errors.replicates && (
                <Text size="xs" c="red">
                  {errors.replicates}
                </Text>
              )}
            </Table.Td>
          </Table.Tr>
          <Table.Tr>
            <Table.Td>
              <Text size="sm" c="dimmed">
                Reportable
              </Text>
            </Table.Td>
            <Table.Td>
              <Group gap="xs">
                <Text fw={700} size="lg">
                  {r.reportable ?? '—'}
                  {r.reportable && r.unit && r.format === 'NUMERIC' ? ` ${r.unit}` : ''}
                </Text>
                {r.mixed && (
                  <Tooltip label="Some replicates are qualified (e.g. <LOQ) and were left out of the mean" withArrow>
                    <Badge color="orange" variant="light">
                      mixed
                    </Badge>
                  </Tooltip>
                )}
                {r.reportableNumeric !== null && r.reportable !== String(r.reportableNumeric) && (
                  <Text size="xs" c="dimmed">
                    unrounded {r.reportableNumeric}
                  </Text>
                )}
              </Group>
              {editable && (
                <Text size="xs" c="dimmed">
                  Calculated by the server when you save.
                </Text>
              )}
            </Table.Td>
          </Table.Tr>
          <Table.Tr>
            <Table.Td>
              <Text size="sm" c="dimmed">
                Test date · reference
              </Text>
            </Table.Td>
            <Table.Td>
              <Group gap="xs">
                <TextInput size="xs" type="date" value={testDate} max={timepoint.siteToday} disabled={!editable}
                           onChange={(e) => setTestDate(e.currentTarget.value)} error={errors.testDate} />
                <TextInput size="xs" w={220} placeholder={timepoint.referenceRequired ? 'Reference (required)' : 'Reference (notebook, LIMS, CDS)'}
                           value={reference} disabled={!editable} onChange={(e) => setReference(e.currentTarget.value)}
                           error={errors.reference} />
                {r.analystName && (
                  <Text size="xs" c="dimmed">
                    Analyst {r.analystName}
                  </Text>
                )}
              </Group>
            </Table.Td>
          </Table.Tr>
          {(r.notTestedReason || r.submittedAt) && (
            <Table.Tr>
              <Table.Td />
              <Table.Td>
                <Text size="xs" c="dimmed">
                  {r.notTestedReason ? `Not tested: ${r.notTestedReason}` : `Submitted ${formatInstant(r.submittedAt!)}`}
                </Text>
              </Table.Td>
            </Table.Tr>
          )}
        </Table.Tbody>
      </Table>

      {editable && (
        <Group justify="flex-end" mt="xs">
          <Button variant="subtle" color="gray" size="xs" onClick={() => setNotTesting(true)}>
            Not tested…
          </Button>
          <Button variant="default" size="xs" loading={save.isPending} onClick={() => save.mutate()}>
            Save draft
          </Button>
          <Button size="xs" loading={submit.isPending} disabled={values.some((v) => !v.trim())} onClick={() => submit.mutate()}>
            Submit for review
          </Button>
        </Group>
      )}
      <ReasonModal
        opened={notTesting}
        title={`${r.testName} not tested`}
        description="The test wasn't performed for this time point. The reason goes to review and into the audit trail."
        confirmLabel="Record as not tested"
        busy={notTested.isPending}
        onCancel={() => setNotTesting(false)}
        onConfirm={(reason) => notTested.mutate(reason)}
      />
    </Card>
  );
}
