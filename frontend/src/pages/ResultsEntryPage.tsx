import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from '@tanstack/react-router';
import { Alert, Anchor, Badge, Button, Card, Center, Group, Loader, Modal, Stack, Table, Text, Textarea, TextInput, Tooltip } from '@mantine/core';
import { ApiError } from '../api/http';
import { resultKeys, resultsApi, type TestResult, type TimepointResults } from '../api/results';
import { studyKeys } from '../api/studies';
import { testingKeys } from '../api/testing';
import { useSession } from '../auth/SessionProvider';
import { FLAG_COLORS, FlagBadges } from '../components/FlagBadges';
import { toFormErrors } from '../components/formErrors';
import { formatInstant } from '../components/format';
import { IconTest } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { PageHeader } from '../components/PageHeader';
import { ReasonModal } from '../components/ReasonModal';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../scheduling/pullDates';
import { ReviewBar, ReviewLine } from './ResultReview';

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

function alertLimits(r: TestResult): string | null {
  if (r.alertLower !== null && r.alertUpper !== null) {
    return `alert ${r.alertLower} – ${r.alertUpper}`;
  }
  if (r.alertLower !== null) {
    return `alert ≥ ${r.alertLower}`;
  }
  return r.alertUpper !== null ? `alert ≤ ${r.alertUpper}` : null;
}

/** A saved replicate outside the replicate limits, as long as it isn't being changed: a red border. */
function replicateOut(r: TestResult, index: number, value: string): boolean {
  const saved = r.replicates.find((x) => x.no === index + 1);
  return saved !== undefined && saved.oos && saved.raw === value;
}

/** The colour of the reportable value: red OOS, orange alert, purple OOT (eSTAR BR-047). */
function flagColor(r: TestResult): string | undefined {
  if (r.oos) {
    return FLAG_COLORS.OOS;
  }
  if (r.alert) {
    return FLAG_COLORS.ALERT;
  }
  return r.oot ? FLAG_COLORS.OOT : undefined;
}

/**
 * Results entry for one time point in testing (URS-RES-002/003/004): per test the replicates (numbers, or
 * qualifiers such as <LOQ, ND, <0.05), test date and reference; the server calculates the reportable result,
 * rounded to the specification's decimals. Save as often as needed, then submit for review; a test that wasn't
 * performed is recorded with a reason. Every save flags the result OOS, alert or OOT (URS-RES-005, URS-OOT-002);
 * investigators link flagged results to their investigation (URS-OOT-004).
 */
export function ResultsEntryPage() {
  const { timepointId } = useParams({ strict: false }) as { timepointId: string };
  const navigate = useNavigate();
  const data = useQuery({ queryKey: resultKeys.timepoint(timepointId), queryFn: () => resultsApi.timepoint(timepointId) });
  const d = data.data;
  const [selected, setSelected] = useState<string[]>([]);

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
  const submitted = d.results.filter((r) => !['PLANNED', 'IN_PROGRESS', 'REJECTED'].includes(r.status)).length;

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
      {!d.editable && !d.canReview && !d.canApprove && (
        <Alert color="gray" variant="light" py={8}>
          {d.status === 'PULLED'
            ? 'Testing hasn’t started for this time point: start it on the Testing page.'
            : d.status === 'COMPLETED'
              ? 'All results are approved and locked; this time point is complete.'
              : 'Read only: results are entered for time points in testing, by users who enter results at the site.'}
        </Alert>
      )}
      <ReviewBar d={d} selected={selected} setSelected={setSelected} />
      {d.results.length === 0 && <Text c="dimmed">No tests are planned for this time point.</Text>}
      {d.results.map((r) => (
        <ResultCard
          key={r.id}
          timepoint={d}
          result={r}
          selected={selected.includes(r.id)}
          toggle={() => setSelected(selected.includes(r.id) ? selected.filter((x) => x !== r.id) : [...selected, r.id])}
        />
      ))}
    </Stack>
  );
}

function ResultCard({ timepoint, result: r, selected, toggle }: {
  timepoint: TimepointResults;
  result: TestResult;
  selected: boolean;
  toggle: () => void;
}) {
  const queryClient = useQueryClient();
  const { can } = useSession();
  const [linking, setLinking] = useState(false);
  const editable = timepoint.editable && ['PLANNED', 'IN_PROGRESS', 'REJECTED'].includes(r.status);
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
    void queryClient.invalidateQueries({ queryKey: resultKeys.review });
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
    <Card withBorder radius="md" style={selected ? { borderColor: 'var(--mantine-primary-color-filled)' } : undefined}>
      <ReviewLine d={timepoint} r={r} selected={selected} toggle={toggle} />
      <Group justify="space-between" align="flex-start" mb="xs" wrap="nowrap">
        <div>
          <Text fw={600}>{r.testName}</Text>
          <Text size="xs" c="dimmed">
            Specification {limits(r)}
            {alertLimits(r) ? ` · ${alertLimits(r)}` : ''}
            {r.format === 'NUMERIC' ? ` · ${r.replicatesRequired} ${r.replicatesRequired === 1 ? 'replicate' : 'replicates'}` : ''}
            {r.decimals !== null ? ` · ${r.decimals} decimals` : ''}
          </Text>
        </div>
        <Group gap="xs" wrap="nowrap">
          <FlagBadges oos={r.oos} alert={r.alert} oot={r.oot} reason={r.flagReason} />
          <StatusBadge status={r.status} />
        </Group>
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
              <Group gap="xs" wrap="wrap" align="flex-start">
                {values.map((v, i) => (
                  <TextInput
                    key={i}
                    size="xs"
                    w={r.format === 'TEXT' ? 260 : 110}
                    placeholder={r.format === 'TEXT' ? 'What you observe, e.g. Conforms' : `#${i + 1}`}
                    value={v}
                    disabled={!editable}
                    error={!!errors[`replicates[${i}]`] || replicateOut(r, i, v)}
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
              {editable && r.format === 'TEXT' && (
                <Group gap={6} mt={4}>
                  <Text size="xs" c="dimmed">
                    Compare with the specification above and record what you observe:
                  </Text>
                  {['Conforms', 'Does not conform'].map((option) => (
                    <Button key={option} size="compact-xs" variant="light"
                            onClick={() => setValues(values.map((v, i) => (i === 0 ? option : v)))}>
                      {option}
                    </Button>
                  ))}
                </Group>
              )}
              {values.map((_, i) =>
                errors[`replicates[${i}]`] ? (
                  <Text key={i} size="xs" c="red" mt={4}>
                    {values.length > 1 ? `Replicate ${i + 1}: ` : ''}
                    {errors[`replicates[${i}]`]}
                  </Text>
                ) : null,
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
                <Text fw={700} size="lg" c={flagColor(r)}>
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
              {r.flagReason && (
                <Text size="xs" c={flagColor(r)}>
                  {r.flagReason}
                </Text>
              )}
              {r.ootChangePct !== null && !r.oot && (
                <Text size="xs" c="dimmed">
                  {r.ootChangePct} % change from {r.ootPrevious} at the previous time point
                </Text>
              )}
              {editable && (
                <Text size="xs" c="dimmed">
                  Calculated and checked against the limits by the server when you save.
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
          {(r.oos || r.oot || r.investigationRef) && (
            <Table.Tr>
              <Table.Td>
                <Text size="sm" c="dimmed">
                  Investigation
                </Text>
              </Table.Td>
              <Table.Td>
                <Group gap="xs">
                  <Text size="sm">{r.investigationRef ?? 'not linked yet'}</Text>
                  {can('investigation.manage') && r.status !== 'CANCELLED' && (
                    <Button size="compact-xs" variant="light" onClick={() => setLinking(true)}>
                      {r.investigationRef ? 'Change…' : 'Link investigation…'}
                    </Button>
                  )}
                </Group>
              </Table.Td>
            </Table.Tr>
          )}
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
      <InvestigationModal opened={linking} result={r} timepointId={timepoint.timepointId} onClose={() => setLinking(false)} />
    </Card>
  );
}

/** Links a flagged result to its investigation (deviation, CAPA or QMS id); changing the link needs a reason. */
function InvestigationModal({ opened, result: r, timepointId, onClose }: {
  opened: boolean;
  result: TestResult;
  timepointId: string;
  onClose: () => void;
}) {
  const queryClient = useQueryClient();
  const [reference, setReference] = useState('');
  const [reason, setReason] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  useEffect(() => {
    if (opened) {
      setReference(r.investigationRef ?? '');
      setReason('');
      setErrors({});
    }
  }, [opened]);
  const changing = r.investigationRef !== null;
  const link = useMutation({
    mutationFn: () => resultsApi.linkInvestigation(r.id, r.version, reference.trim(), reason.trim() || undefined),
    onSuccess: (next) => {
      queryClient.setQueryData(resultKeys.timepoint(timepointId), next);
      void queryClient.invalidateQueries({ queryKey: ['flagged-results'] });
      void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
      notifySuccess(`${r.testName} linked to ${reference.trim()}`);
      onClose();
    },
    onError: (error) => {
      if (error instanceof ApiError && error.status === 400) {
        setErrors(toFormErrors(error.errors));
      }
      notifyError(error);
    },
  });
  return (
    <Modal opened={opened} onClose={onClose} centered title={`Investigation · ${r.testName}`}>
      <Stack>
        {r.flagReason && <Text size="sm">{r.flagReason}</Text>}
        <TextInput label="Investigation" description="Deviation, OOS/OOT investigation, CAPA or QMS id" withAsterisk
                   value={reference} onChange={(e) => setReference(e.currentTarget.value)} error={errors.reference}
                   data-autofocus />
        {changing && (
          <Textarea label="Reason for change" withAsterisk autosize minRows={2} value={reason}
                    onChange={(e) => setReason(e.currentTarget.value)} error={errors.reason} />
        )}
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button loading={link.isPending} disabled={!reference.trim() || (changing && reason.trim().length < 3)}
                  onClick={() => link.mutate()}>
            Link
          </Button>
        </Group>
      </Stack>
    </Modal>
  );
}
