import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import {
  Alert, Anchor, Button, Card, Checkbox, Grid, Group, SegmentedControl, Select, Stack, Switch, Text, TextInput, Title,
} from '@mantine/core';
import { evaluationKeys, evaluationsApi, type RunInput, type Storage } from '../api/evaluations';
import { IconChart } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { PageHeader } from '../components/PageHeader';
import { RegressionChart } from '../evaluation/RegressionChart';

const key = (c: { productId: string; testMethodId: string; conditionCode: string }) =>
  `${c.productId}|${c.testMethodId}|${c.conditionCode}`;

/**
 * Starts an evaluation (URS-EVA-001/005): pick a product, test and storage condition with approved results, the
 * studies (batches) to include, and the method: ICH Q1E (poolability and the shelf-life decision tree) or the
 * eSTAR-compatible regression. Only approved results are offered; what is sent to the engine is stored as run.
 */
export function NewEvaluationPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const choices = useQuery({ queryKey: evaluationKeys.choices, queryFn: () => evaluationsApi.choices() });
  const [picked, setPicked] = useState<string | null>(null);
  const choice = choices.data?.find((c) => key(c) === picked);
  const data = useQuery({
    queryKey: choice ? evaluationKeys.data(choice.productId, choice.testMethodId, choice.conditionCode) : ['evaluations', 'data'],
    queryFn: () => evaluationsApi.data(choice!.productId, choice!.testMethodId, choice!.conditionCode),
    enabled: !!choice,
  });
  const [excluded, setExcluded] = useState<string[]>([]);
  const [mode, setMode] = useState<'Q1E' | 'ESTAR'>('Q1E');
  const [title, setTitle] = useState('');
  const [storage, setStorage] = useState<Storage>('ROOM_TEMPERATURE');
  const [accelerated, setAccelerated] = useState(false);
  const [intermediate, setIntermediate] = useState<string>('NOT_TESTED');
  const [littleChange, setLittleChange] = useState(false);
  const [statistics, setStatistics] = useState(true);

  const studies = (data.data ?? []).filter((s) => !excluded.includes(s.studyId));
  const limits = new Set((data.data ?? []).filter((s) => !excluded.includes(s.studyId)).map((s) => `${s.lowerLimit}|${s.upperLimit}`));
  const sites = new Set(studies.map((s) => s.siteCode));
  const first = studies[0];
  const preview = useMemo(
    () => studies.map((s) => ({ batch: s.lotNumber, points: s.points, band: [], shelfLife: null })),
    [data.data, excluded],
  );

  const run = useMutation({
    mutationFn: (input: RunInput) => evaluationsApi.run(input),
    onSuccess: (d) => {
      queryClient.setQueryData(evaluationKeys.one(d.id), d);
      void queryClient.invalidateQueries({ queryKey: evaluationKeys.list });
      if (d.status === 'FAILED') {
        notifyError(new Error('The engine did not evaluate the data; the reasons are on the evaluation'));
      } else {
        notifySuccess('Evaluation run and stored');
      }
      void navigate({ to: '/evaluations/$evaluationId', params: { evaluationId: d.id } });
    },
    onError: notifyError,
  });
  const submit = () => {
    if (!choice) {
      return;
    }
    run.mutate({
      productId: choice.productId,
      testMethodId: choice.testMethodId,
      conditionCode: choice.conditionCode,
      studyIds: studies.map((s) => s.studyId),
      mode,
      title: title.trim() || undefined,
      ...(mode === 'Q1E'
        ? {
            storage,
            acceleratedSignificantChange: accelerated,
            intermediateSignificantChange: intermediate === 'NOT_TESTED' ? null : intermediate === 'YES',
            longTermLittleChange: littleChange,
            statisticalAnalysis: statistics,
          }
        : {}),
    });
  };

  const problem =
    studies.length === 0
      ? 'Select at least one study.'
      : limits.size > 1
        ? 'The selected studies have different specification limits; evaluate them separately.'
        : sites.size > 1
          ? 'The selected studies are at different sites; an evaluation belongs to one site.'
          : null;

  return (
    <>
      <PageHeader
        icon={<IconChart size={24} />}
        title="New evaluation"
        description="Regression and shelf life from approved results. Pick the data, then the method."
      />
      <Anchor size="xs" mb="xs" onClick={() => void navigate({ to: '/evaluations' })}>
        ← All evaluations
      </Anchor>
      <Grid>
        <Grid.Col span={{ base: 12, md: 4 }}>
          <Stack>
            <Card withBorder radius="md">
              <Title order={5} mb="xs">
                Data
              </Title>
              <Select
                label="Product · test · condition"
                placeholder={choices.isPending ? 'Loading…' : 'Choose'}
                searchable
                data={(choices.data ?? []).map((c) => ({
                  value: key(c),
                  label: `${c.productCode} · ${c.testName} · ${c.conditionLabel} (${c.studies} ${c.studies === 1 ? 'lot' : 'lots'}, ${c.results} results)`,
                }))}
                value={picked}
                onChange={(v) => {
                  setPicked(v);
                  setExcluded([]);
                }}
                nothingFoundMessage="No approved numeric results yet"
              />
              {data.data && (
                <Stack gap={6} mt="sm">
                  <Text size="sm" fw={600}>
                    Studies (batches)
                  </Text>
                  {data.data.map((s) => (
                    <Checkbox
                      key={s.studyId}
                      checked={!excluded.includes(s.studyId)}
                      onChange={(e) =>
                        setExcluded((x) => (e.currentTarget.checked ? x.filter((i) => i !== s.studyId) : [...x, s.studyId]))
                      }
                      label={`${s.studyCode} · lot ${s.lotNumber} · ${s.siteCode}`}
                      description={`${s.points.length} results, up to ${Math.max(...s.points.map((p) => p.time))} months`}
                    />
                  ))}
                </Stack>
              )}
            </Card>
            <Card withBorder radius="md">
              <Title order={5} mb="xs">
                Method
              </Title>
              <SegmentedControl
                fullWidth
                value={mode}
                onChange={(v) => setMode(v as 'Q1E' | 'ESTAR')}
                data={[
                  { value: 'Q1E', label: 'ICH Q1E' },
                  { value: 'ESTAR', label: 'eSTAR compatible' },
                ]}
              />
              <Text size="xs" c="dimmed" mt={6}>
                {mode === 'Q1E'
                  ? 'Poolability of the batches (ANCOVA at 0.25), the 95 % confidence bound and the ICH Q1E extrapolation rules.'
                  : 'Reproduces the legacy eSTAR regression exactly (least squares per batch, shelf life as the last whole month within the limits), for comparison with past reports.'}
              </Text>
              {mode === 'Q1E' && (
                <Stack gap="xs" mt="sm">
                  <Select
                    label="Intended storage"
                    value={storage}
                    onChange={(v) => v && setStorage(v as Storage)}
                    data={[
                      { value: 'ROOM_TEMPERATURE', label: 'Room temperature' },
                      { value: 'REFRIGERATED', label: 'Refrigerated' },
                      { value: 'FROZEN', label: 'Frozen' },
                    ]}
                  />
                  <Switch label="Significant change at accelerated" checked={accelerated} onChange={(e) => setAccelerated(e.currentTarget.checked)} />
                  <Select
                    label="Significant change at intermediate"
                    value={intermediate}
                    onChange={(v) => v && setIntermediate(v)}
                    data={[
                      { value: 'NOT_TESTED', label: 'Not tested' },
                      { value: 'NO', label: 'No' },
                      { value: 'YES', label: 'Yes' },
                    ]}
                  />
                  <Switch label="Little or no change, little variability at long term" checked={littleChange}
                          onChange={(e) => setLittleChange(e.currentTarget.checked)} />
                  <Switch label="Data amenable to statistical analysis" checked={statistics}
                          onChange={(e) => setStatistics(e.currentTarget.checked)} />
                </Stack>
              )}
              <TextInput mt="sm" label="Title" placeholder={choice ? `${choice.productCode} ${choice.testName} ${choice.conditionCode}` : ''}
                         value={title} onChange={(e) => setTitle(e.currentTarget.value)} />
            </Card>
            {choice && problem && <Alert color="orange">{problem}</Alert>}
            <Button disabled={!choice || !!problem} loading={run.isPending} onClick={submit}>
              Run evaluation
            </Button>
          </Stack>
        </Grid.Col>
        <Grid.Col span={{ base: 12, md: 8 }}>
          <Card withBorder radius="md">
            <Title order={5} mb="xs">
              Approved results
            </Title>
            {choice && first ? (
              <RegressionChart series={preview} lowerLimit={first.lowerLimit} upperLimit={first.upperLimit} shelfLife={null} unit={first.unit} />
            ) : (
              <Text size="sm" c="dimmed">
                Choose the data to see the results here.
              </Text>
            )}
            {choice && first && (
              <Group mt="xs" gap="lg">
                <Text size="xs" c="dimmed">
                  Specification: {first.lowerLimit ?? '–'} to {first.upperLimit ?? '–'} {first.unit ?? ''}
                </Text>
                <Text size="xs" c="dimmed">
                  Time in months (weeks and days converted at 30.4375 days a month)
                </Text>
              </Group>
            )}
          </Card>
        </Grid.Col>
      </Grid>
    </>
  );
}
