import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert,
  Badge,
  Button,
  Card,
  Center,
  Checkbox,
  Collapse,
  Group,
  Loader,
  NumberInput,
  Select,
  Stack,
  Table,
  Text,
  TextInput,
  ThemeIcon,
  Title,
} from '@mantine/core';
import { ApiError } from '../api/http';
import { studiesApi, studyKeys } from '../api/studies';
import type { LabelFormat, LabelOptions } from '../api/types';
import { formatInstant } from '../components/format';
import { toFormErrors } from '../components/formErrors';
import { IconList } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { formatDay } from './pullDates';

const FORMATS: { value: LabelFormat; label: string }[] = [
  { value: 'PDF_LABELS', label: 'PDF, one label per page (label printer)' },
  { value: 'PDF_SHEET', label: 'PDF on Letter sheets (office printer)' },
  { value: 'ZPL', label: 'ZPL (Zebra printer)' },
];

function download(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

/**
 * Sample labels (URS-LBL-002/003/004): pick time points and copies (one label per planned unit by default), a
 * fixed template and a format, and print. Printing a barcode again is a reprint and needs a reason. The print log
 * lists every job. Before approval the time points are the protocol's planned ones; their barcodes stay the same.
 */
export function LabelsCard({ studyId, canReprint }: { studyId: string; canReprint: boolean }) {
  const queryClient = useQueryClient();
  const options = useQuery({ queryKey: studyKeys.labels(studyId), queryFn: () => studiesApi.labels(studyId) });
  const data = options.data;
  const [template, setTemplate] = useState<string | null>('STD_2D');
  const [format, setFormat] = useState<LabelFormat>('PDF_LABELS');
  const [copies, setCopies] = useState<Record<number, number | string>>({});
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [reason, setReason] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [showLog, setShowLog] = useState(false);

  useEffect(() => {
    if (data && Object.keys(copies).length === 0) {
      setCopies(Object.fromEntries(data.timepoints.map((t) => [t.seq, Math.max(1, t.unitsPlanned)])));
      // by default: what has never been printed
      setSelected(new Set(data.timepoints.filter((t) => t.printed === 0 && t.status !== 'PULLED').map((t) => t.seq)));
    }
  }, [data]);

  const chosen = (data?.timepoints ?? []).filter((t) => selected.has(t.seq));
  const reprint = chosen.some((t) => t.printed > 0);
  const total = chosen.reduce((n, t) => n + (Number(copies[t.seq]) || 0), 0);

  const print = useMutation({
    mutationFn: () =>
      studiesApi.printLabels(studyId, {
        templateCode: template ?? 'STD_2D',
        format,
        items: chosen.map((t) => ({ seq: t.seq, copies: Number(copies[t.seq]) || 1 })),
        ...(reprint ? { reason: reason.trim() } : {}),
      }),
    onSuccess: ({ blob, filename }) => {
      download(blob, filename);
      void queryClient.invalidateQueries({ queryKey: studyKeys.labels(studyId) });
      void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
      notifySuccess(`${total} labels ${reprint ? 'reprinted' : 'printed'} (${filename})`);
      setReason('');
      setErrors({});
      setSelected(new Set());
    },
    onError: (error) => {
      if (error instanceof ApiError && error.status === 400) {
        setErrors(toFormErrors(error.errors));
      }
      notifyError(error);
    },
  });

  return (
    <Card withBorder radius="md" className="arq-fade-in">
      <Group gap="xs" wrap="nowrap" mb="sm">
        <ThemeIcon size={28} radius="md" variant="light" color="indigo" style={{ flexShrink: 0 }}>
          <IconList />
        </ThemeIcon>
        <div>
          <Title order={5}>Labels</Title>
          <Text size="xs" c="dimmed">
            One label per unit; the barcode (study ID and time point) is what the pull scan checks.
          </Text>
        </div>
      </Group>
      {!data ? (
        <Center h={80}>
          <Loader size="sm" />
        </Center>
      ) : (
        <Stack gap="sm">
          {data.requiredForApproval && data.planned && (
            <Alert color="blue" variant="light" py={8}>
              <Text size="sm">This site requires the labels to be printed before the study is approved.</Text>
            </Alert>
          )}
          <LabelTable data={data} selected={selected} setSelected={setSelected} copies={copies} setCopies={setCopies} />
          <Group grow align="flex-start">
            <Select label="Template" value={template} onChange={setTemplate} allowDeselect={false}
                    data={data.templates.map((t) => ({ value: t.code, label: `${t.name} (${t.symbology === 'CODE128' ? 'Code 128' : 'Data Matrix'})` }))} />
            <Select label="Format" value={format} onChange={(v) => v && setFormat(v as LabelFormat)} allowDeselect={false}
                    data={FORMATS} />
          </Group>
          {reprint && (
            <TextInput
              label="Reason for the reprint"
              withAsterisk
              value={reason}
              onChange={(e) => setReason(e.currentTarget.value)}
              error={errors.reason ?? (!canReprint ? 'You may not reprint labels (permission label.reprint)' : undefined)}
              description="Some of these labels were printed before"
            />
          )}
          <Group justify="space-between">
            <Button variant="subtle" size="compact-sm" onClick={() => setShowLog((v) => !v)}>
              {showLog ? 'Hide' : 'Show'} print log ({data.jobs.length})
            </Button>
            <Button
              loading={print.isPending}
              disabled={chosen.length === 0 || total < 1 || (reprint && (!canReprint || reason.trim().length < 3))}
              onClick={() => print.mutate()}
            >
              {reprint ? 'Reprint' : 'Print'} {total} {total === 1 ? 'label' : 'labels'}
            </Button>
          </Group>
          <Collapse expanded={showLog}>
            <PrintLog data={data} />
          </Collapse>
        </Stack>
      )}
    </Card>
  );
}

function LabelTable({
  data,
  selected,
  setSelected,
  copies,
  setCopies,
}: {
  data: LabelOptions;
  selected: Set<number>;
  setSelected: (s: Set<number>) => void;
  copies: Record<number, number | string>;
  setCopies: (c: Record<number, number | string>) => void;
}) {
  const all = data.timepoints.length > 0 && data.timepoints.every((t) => selected.has(t.seq));
  return (
    <Table verticalSpacing={2} striped>
      <Table.Thead>
        <Table.Tr>
          <Table.Th w={36}>
            <Checkbox size="xs" checked={all} aria-label="All time points"
                      onChange={() => setSelected(all ? new Set() : new Set(data.timepoints.map((t) => t.seq)))} />
          </Table.Th>
          <Table.Th>Time point</Table.Th>
          <Table.Th>Pull date</Table.Th>
          <Table.Th>Barcode</Table.Th>
          <Table.Th ta="right">Labels</Table.Th>
          <Table.Th>Printed</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {data.timepoints.map((t) => (
          <Table.Tr key={t.seq}>
            <Table.Td>
              <Checkbox size="xs" checked={selected.has(t.seq)} aria-label={`Label ${t.label}`}
                        onChange={() => {
                          const next = new Set(selected);
                          if (next.has(t.seq)) {
                            next.delete(t.seq);
                          } else {
                            next.add(t.seq);
                          }
                          setSelected(next);
                        }} />
            </Table.Td>
            <Table.Td>
              <Text size="sm" fw={600}>
                {t.label}
              </Text>
            </Table.Td>
            <Table.Td>
              <Text size="xs">{formatDay(t.pullDate)}</Text>
            </Table.Td>
            <Table.Td>
              <Text size="xs" ff="monospace">
                {t.barcode}
              </Text>
            </Table.Td>
            <Table.Td ta="right">
              <NumberInput size="xs" w={70} ml="auto" min={1} max={500} allowDecimal={false} allowNegative={false}
                           value={copies[t.seq] ?? ''} onChange={(v) => setCopies({ ...copies, [t.seq]: v })} />
            </Table.Td>
            <Table.Td>
              {t.printed > 0 ? (
                <Badge size="sm" variant="light" color="teal">
                  {t.printed} printed
                </Badge>
              ) : (
                <Text size="xs" c="dimmed">
                  not yet
                </Text>
              )}
            </Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  );
}

function PrintLog({ data }: { data: LabelOptions }) {
  if (data.jobs.length === 0) {
    return (
      <Text size="sm" c="dimmed">
        Nothing printed yet.
      </Text>
    );
  }
  return (
    <Table verticalSpacing={2}>
      <Table.Thead>
        <Table.Tr>
          <Table.Th>Printed</Table.Th>
          <Table.Th>By</Table.Th>
          <Table.Th>Template · format</Table.Th>
          <Table.Th ta="right">Labels</Table.Th>
          <Table.Th>Barcodes</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {data.jobs.map((j) => (
          <Table.Tr key={j.id}>
            <Table.Td>
              <Text size="xs">{formatInstant(j.printedAt)}</Text>
              {j.reprint && (
                <Badge size="xs" color="orange" variant="light">
                  reprint
                </Badge>
              )}
            </Table.Td>
            <Table.Td>
              <Text size="xs">{j.printedBy}</Text>
            </Table.Td>
            <Table.Td>
              <Text size="xs">
                {j.templateCode} · {j.format}
              </Text>
              {j.reason && (
                <Text size="xs" c="dimmed">
                  {j.reason}
                </Text>
              )}
            </Table.Td>
            <Table.Td ta="right">{j.labelCount}</Table.Td>
            <Table.Td>
              <Text size="xs" ff="monospace" lineClamp={2} title={`SHA-256 ${j.sha256}`}>
                {j.barcodes.join(', ')}
              </Text>
            </Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  );
}
