import { useEffect, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Alert, Badge, Button, Group, Modal, NumberInput, Stack, Table, Text, TextInput, Textarea } from '@mantine/core';
import { ApiError } from '../api/http';
import { schedulingApi } from '../api/scheduling';
import { studyKeys } from '../api/studies';
import type { RecordedPull } from '../api/types';
import { toFormErrors } from '../components/formErrors';
import { notifyError, notifySuccess } from '../components/notify';
import { outOfWindow, type PullTarget } from './pullCalendar';
import { formatDay, todayIso } from './pullDates';


/**
 * Records one or more pulls on one date (URS-INV-002): all or none. One pull: the units (planned by default) and
 * an optional barcode scan, which must match the time point. Several: each with its planned units. A pull outside
 * its window needs a comment. The server checks everything again.
 */
export function PullModal({
  targets,
  today,
  onClose,
  onDone,
}: {
  targets: PullTarget[];
  /** the site's calendar date; defaults to the browser's */
  today?: string;
  onClose: () => void;
  onDone?: (recorded: RecordedPull[]) => void;
}) {
  const queryClient = useQueryClient();
  const opened = targets.length > 0;
  const single = targets.length === 1 ? targets[0] : undefined;
  const maxDate = today ?? todayIso();
  const [date, setDate] = useState(maxDate);
  const [units, setUnits] = useState<number | string>('');
  const [scan, setScan] = useState('');
  const [comment, setComment] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const key = targets.map((t) => t.timepointId).join(',');

  useEffect(() => {
    if (opened) {
      setDate(maxDate);
      setUnits(single?.unitsPlanned ?? '');
      setScan('');
      setComment('');
      setErrors({});
    }
  }, [key]);

  const outside = targets.filter((t) => outOfWindow(t, date) !== null);
  const needsComment = outside.length > 0;

  const save = useMutation({
    mutationFn: () =>
      schedulingApi.recordPulls({
        pulledOn: date,
        items: targets.map((t) => ({
          timepointId: t.timepointId,
          expectedVersion: t.version,
          ...(single && typeof units === 'number' ? { units } : {}),
          ...(single && scan.trim() ? { scannedLabel: scan.trim() } : {}),
        })),
        ...(comment.trim() ? { comment: comment.trim() } : {}),
      }),
    onSuccess: (recorded) => {
      void queryClient.invalidateQueries({ queryKey: ['pulls'] });
      void queryClient.invalidateQueries({ queryKey: studyKeys.all });
      for (const id of new Set(recorded.map((r) => r.studyId))) {
        void queryClient.invalidateQueries({ queryKey: studyKeys.schedule(id) });
        void queryClient.invalidateQueries({ queryKey: studyKeys.inventory(id) });
        void queryClient.invalidateQueries({ queryKey: studyKeys.study(id) });
      }
      void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
      notifySuccess(
        recorded.length === 1
          ? `${recorded[0]!.studyCode} ${recorded[0]!.label}: ${recorded[0]!.units} units pulled`
          : `${recorded.length} pulls recorded`,
      );
      onDone?.(recorded);
      onClose();
    },
    onError: (error) => {
      if (error instanceof ApiError && error.status === 400) {
        const e = toFormErrors(error.errors);
        // items[0].units → units, items[0].scannedLabel → scannedLabel
        const flat: Record<string, string> = {};
        for (const [k, v] of Object.entries(e)) {
          flat[k.replace(/^items\[\d+\]\./, '')] = v;
        }
        setErrors(flat);
      }
      notifyError(error);
    },
  });

  return (
    <Modal
      opened={opened}
      onClose={onClose}
      centered
      size={single ? 'md' : 'lg'}
      title={single ? `Record pull: ${single.studyCode} · ${single.label}` : `Record ${targets.length} pulls`}
    >
      <Stack>
        {single ? (
          <Text size="sm" c="dimmed">
            Window {formatDay(single.windowFrom)} – {formatDay(single.windowTo)}. The units come out of the study's
            stock for testing; the pull and its units go into the inventory ledger and the audit trail.
          </Text>
        ) : (
          <Table verticalSpacing={2}>
            <Table.Tbody>
              {targets.map((t) => (
                <Table.Tr key={t.timepointId}>
                  <Table.Td>
                    {t.studyCode} · {t.label}
                  </Table.Td>
                  <Table.Td ta="right">{t.unitsPlanned} units</Table.Td>
                  <Table.Td>
                    {outOfWindow(t, date) && (
                      <Badge size="sm" color="orange" variant="light">
                        {outOfWindow(t, date)!.toLowerCase()}
                      </Badge>
                    )}
                  </Table.Td>
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        )}

        <Group grow align="flex-start">
          <TextInput type="date" label="Date pulled" withAsterisk value={date} max={maxDate}
                     onChange={(e) => setDate(e.currentTarget.value)} error={errors.pulledOn} />
          {single && (
            <NumberInput label="Units" withAsterisk min={1} max={single.unitsPlanned} allowDecimal={false}
                         allowNegative={false} value={units} onChange={setUnits} error={errors.units}
                         description={`${single.unitsPlanned} planned`} />
          )}
        </Group>
        {single && (
          <TextInput
            label="Scan the sample label (optional)"
            description="Scan with a barcode scanner or type it; a different study or time point blocks the pull"
            placeholder={`${single.studyCode}-…`}
            value={scan}
            onChange={(e) => setScan(e.currentTarget.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                e.preventDefault();     // scanners send Enter after the code
              }
            }}
            error={errors.scannedLabel}
          />
        )}

        {needsComment && (
          <Alert color="orange" variant="light" py={8}>
            <Text size="sm">
              {outside.length === 1
                ? `${outside[0]!.studyCode} ${outside[0]!.label} is pulled ${outOfWindow(outside[0]!, date)!.toLowerCase()}`
                : `${outside.length} pulls are outside their window`}
              {' '}(window {formatDay(outside[0]!.windowFrom)} – {formatDay(outside[0]!.windowTo)}). Say why; it is
              recorded with the pull and flagged on the schedule.
            </Text>
          </Alert>
        )}
        <Textarea label="Comment" withAsterisk={needsComment} autosize minRows={2} maxLength={1000} value={comment}
                  onChange={(e) => setComment(e.currentTarget.value)} error={errors.comment} />

        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button
            loading={save.isPending}
            disabled={!date || (needsComment && comment.trim().length < 3) || (single !== undefined && units === '')}
            onClick={() => save.mutate()}
          >
            {single ? 'Record pull' : `Record ${targets.length} pulls`}
          </Button>
        </Group>
      </Stack>
    </Modal>
  );
}
