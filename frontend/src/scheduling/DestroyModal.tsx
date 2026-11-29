import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Alert, Autocomplete, Button, Group, Modal, NumberInput, Select, Stack, Text, TextInput, Textarea } from '@mantine/core';
import { studiesApi } from '../api/studies';
import { goToReauth } from '../auth/navigation';
import { rememberPendingSignature } from '../signing/pendingSignature';
import { todayIso } from './pullDates';

const METHODS = ['Incineration', 'Hazardous waste contractor', 'Chemical deactivation', 'Returned to supplier'];

/** What the destruction needs after the signing round trip (stored with the pending signature). */
export interface DestroyPayload {
  units: number;
  destroyedOn: string;
  method: string;
  witnessUserId: string;
  comment?: string;
}

/**
 * Destruction of units (URS-INV-006): units, date, method and a witness, then an e-signature with the meaning
 * DESTRUCTION (re-authentication for the study at the version shown). The witness signs afterwards.
 */
export function DestroyModal({
  opened,
  studyId,
  studyCode,
  studyVersion,
  maxUnits,
  hint,
  today,
  onClose,
}: {
  opened: boolean;
  studyId: string;
  studyCode: string;
  studyVersion: number;
  /** units that may be destroyed now */
  maxUnits: number;
  /** why the maximum is what it is */
  hint: string;
  today?: string;
  onClose: () => void;
}) {
  const maxDate = today ?? todayIso();
  const [units, setUnits] = useState<number | string>('');
  const [date, setDate] = useState(maxDate);
  const [method, setMethod] = useState('');
  const [witness, setWitness] = useState<string | null>(null);
  const [comment, setComment] = useState('');
  const witnesses = useQuery({
    queryKey: ['destruction-witnesses', studyId],
    queryFn: () => studiesApi.destructionWitnesses(studyId),
    enabled: opened,
  });

  useEffect(() => {
    if (opened) {
      setUnits(maxUnits > 0 ? maxUnits : '');
      setDate(maxDate);
      setMethod('');
      setWitness(null);
      setComment('');
    }
  }, [opened]);

  const valid = typeof units === 'number' && units >= 1 && units <= maxUnits && !!date && method.trim() !== '' && !!witness;
  const sign = () => {
    if (!valid) {
      return;
    }
    const payload: DestroyPayload = {
      units: units as number,
      destroyedOn: date,
      method: method.trim(),
      witnessUserId: witness!,
      ...(comment.trim() ? { comment: comment.trim() } : {}),
    };
    rememberPendingSignature({
      recordType: 'STUDY',
      recordId: studyId,
      expectedVersion: studyVersion,
      comment: comment.trim(),
      action: 'DESTROY',
      payload: { ...payload },
      createdAt: Date.now(),
    });
    goToReauth('SIGN', `/studies/${studyId}?signing=1`, { recordType: 'STUDY', recordId: studyId, recordVersion: studyVersion });
  };

  return (
    <Modal opened={opened} onClose={onClose} centered title={`Record destruction: ${studyCode}`}>
      <Stack>
        <Text size="sm" c="dimmed">
          {hint}
        </Text>
        {maxUnits === 0 && (
          <Alert color="orange" variant="light" py={8}>
            No units can be destroyed now.
          </Alert>
        )}
        <Group grow align="flex-start">
          <NumberInput label="Units" withAsterisk min={1} max={maxUnits} allowDecimal={false} allowNegative={false}
                       value={units} onChange={setUnits} description={`at most ${maxUnits}`} />
          <TextInput type="date" label="Destroyed on" withAsterisk value={date} max={maxDate}
                     onChange={(e) => setDate(e.currentTarget.value)} />
        </Group>
        <Autocomplete label="Method" withAsterisk data={METHODS} value={method} onChange={setMethod} maxLength={200}
                      placeholder="How the units were destroyed" />
        <Select label="Witness" withAsterisk searchable value={witness} onChange={setWitness}
                data={(witnesses.data ?? []).map((w) => ({ value: w.userId, label: w.name }))}
                placeholder={witnesses.isPending ? 'Loading…' : 'Who saw the units destroyed'}
                description="Signs the destruction afterwards with their own password" />
        <Textarea label="Comment" autosize minRows={2} maxLength={1000} value={comment}
                  onChange={(e) => setComment(e.currentTarget.value)} />
        <Text size="xs" c="dimmed">
          Next you confirm your password: you are signing the destruction electronically with the meaning
          <b> Destruction</b>.
        </Text>
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button color="red" disabled={!valid} onClick={sign}>
            Sign and record
          </Button>
        </Group>
      </Stack>
    </Modal>
  );
}
