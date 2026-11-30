import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Button, Group, Modal, NumberInput, Stack, Text, TextInput, Textarea } from '@mantine/core';
import { ApiError } from '../api/http';
import { studiesApi, studyKeys } from '../api/studies';
import { toFormErrors } from '../components/formErrors';
import { notifyError, notifySuccess } from '../components/notify';
import { todayIso } from './pullDates';

/** A pulled time point that needs more units. */
export interface ExtraPullTarget {
  timepointId: string;
  studyId: string;
  studyCode: string;
  label: string;
  pulledOn: string;
}

/**
 * Extra pull (URS-INV-003, BR-037): more units for a pulled time point, from the reserve only, with a comment.
 * The site must allow extra pulls; the server checks the reserve left.
 */
export function ExtraPullModal({ target, today, onClose }: { target: ExtraPullTarget | null; today?: string; onClose: () => void }) {
  const queryClient = useQueryClient();
  const maxDate = today ?? todayIso();
  const [units, setUnits] = useState<number | string>(1);
  const [date, setDate] = useState(maxDate);
  const [comment, setComment] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const inventory = useQuery({
    queryKey: studyKeys.inventory(target?.studyId ?? ''),
    queryFn: () => studiesApi.inventory(target!.studyId),
    enabled: target !== null,
  });
  const reserveLeft = inventory.data?.balance.reserveAvailable;

  useEffect(() => {
    if (target) {
      setUnits(1);
      setDate(maxDate);
      setComment('');
      setErrors({});
    }
  }, [target?.timepointId]);

  const save = useMutation({
    mutationFn: (t: ExtraPullTarget) =>
      studiesApi.extraPull(t.timepointId, { units: Number(units), pulledOn: date, comment: comment.trim() }),
    onSuccess: (next, t) => {
      queryClient.setQueryData(studyKeys.inventory(t.studyId), next);
      void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
      notifySuccess(`${t.studyCode} ${t.label}: ${units} extra units pulled from the reserve`);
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
    <Modal opened={target !== null} onClose={onClose} centered
           title={`Extra pull: ${target?.studyCode ?? ''} · ${target?.label ?? ''}`}>
      <Stack>
        <Text size="sm" c="dimmed">
          Extra units come out of the reserve only
          {reserveLeft !== undefined ? ` (${reserveLeft} left)` : ''}. The site must allow extra pulls; the comment
          goes into the ledger and the audit trail.
        </Text>
        <Group grow align="flex-start">
          <NumberInput label="Units" withAsterisk min={1} max={reserveLeft || undefined} allowDecimal={false}
                       allowNegative={false} value={units} onChange={setUnits} error={errors.units} />
          <TextInput type="date" label="Date pulled" withAsterisk value={date} min={target?.pulledOn} max={maxDate}
                     onChange={(e) => setDate(e.currentTarget.value)} error={errors.pulledOn} />
        </Group>
        <Textarea label="Why are extra units needed?" withAsterisk autosize minRows={2} maxLength={1000}
                  value={comment} onChange={(e) => setComment(e.currentTarget.value)} error={errors.comment} />
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button loading={save.isPending} disabled={comment.trim().length < 3 || units === '' || !date}
                  onClick={() => target && save.mutate(target)}>
            Record extra pull
          </Button>
        </Group>
      </Stack>
    </Modal>
  );
}
