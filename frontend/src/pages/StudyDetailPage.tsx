import { useEffect, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams, useSearch } from '@tanstack/react-router';
import {
  Alert,
  Anchor,
  Badge,
  Button,
  Card,
  Center,
  Grid,
  Group,
  Loader,
  Modal,
  NumberInput,
  Select,
  SimpleGrid,
  Stack,
  Table,
  Text,
  Textarea,
  TextInput,
  ThemeIcon,
  Title,
  Tooltip,
} from '@mantine/core';
import { ApiError } from '../api/http';
import { dictionariesApi, keys } from '../api/masterdata';
import { studiesApi, studyKeys } from '../api/studies';
import type { DictionaryValue, Signature, StudyDetails, StudyInventory, StudySchedule, StudyTimepoint, StudyUpdateInput } from '../api/types';
import { RecordHistory } from '../audit/RecordHistory';
import { useSession } from '../auth/SessionProvider';
import { goToReauth } from '../auth/navigation';
import { formatInstant, label } from '../components/format';
import { toFormErrors } from '../components/formErrors';
import { IconCalendar, IconEdit, IconPlus, IconReject, IconSend, IconSignature, IconStudy } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { ReasonModal } from '../components/ReasonModal';
import { StatusBadge } from '../components/StatusBadge';
import { ExtraPullModal, type ExtraPullTarget } from '../scheduling/ExtraPullModal';
import { InventoryCard } from '../scheduling/InventoryCard';
import { LabelsCard } from '../scheduling/LabelsCard';
import { PullModal } from '../scheduling/PullModal';
import type { PullTarget } from '../scheduling/pullCalendar';
import { PullDatePreviewCard } from '../scheduling/PullDatePreviewCard';
import { formatDay, ruleText } from '../scheduling/pullDates';
import { rememberPendingSignature, takeAnyPendingSignature } from '../signing/pendingSignature';
import type { DestroyPayload } from '../scheduling/DestroyModal';

type ReasonAction = 'reject' | 'discard' | 'attest';

/** One study: details, its other conditions, the schedule (planned or generated), workflow and signatures. */
export function StudyDetailPage() {
  const { studyId = '' } = useParams({ strict: false }) as { studyId?: string };
  const search = useSearch({ strict: false }) as { signing?: string };
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { me, can } = useSession();

  const details = useQuery({ queryKey: studyKeys.study(studyId), queryFn: () => studiesApi.get(studyId) });
  const d = details.data;
  const approved = d?.study.status === 'APPROVED' || d?.study.status === 'COMPLETED';
  const schedule = useQuery({
    queryKey: studyKeys.schedule(studyId),
    queryFn: () => studiesApi.schedule(studyId),
    enabled: !!d && approved && can('schedule.view'),
  });

  const applied = (next: StudyDetails, message: string) => {
    queryClient.setQueryData(studyKeys.study(studyId), next);
    void queryClient.invalidateQueries({ queryKey: studyKeys.all });
    void queryClient.invalidateQueries({ queryKey: studyKeys.schedule(studyId) });
    // approval turns the planned time points into the stored schedule; termination ends labelling
    void queryClient.invalidateQueries({ queryKey: studyKeys.labels(studyId) });
    void queryClient.invalidateQueries({ queryKey: studyKeys.inventory(studyId) });
    notifySuccess(message);
  };

  const submit = useMutation({
    mutationFn: () => studiesApi.submit(studyId, d!.version),
    onSuccess: (n) =>
      applied(n, n.study.status === 'APPROVED' ? `${n.study.studyCode} is approved (no approval configured)` : `${n.study.studyCode} submitted for approval`),
    onError: notifyError,
  });
  const [reasonAction, setReasonAction] = useState<ReasonAction | null>(null);
  const withReason = useMutation({
    mutationFn: async ({ action, reason }: { action: ReasonAction; reason: string }): Promise<StudyDetails | null> => {
      if (action === 'reject') return studiesApi.reject(studyId, d!.version, reason);
      if (action === 'attest') return studiesApi.attestBackEntry(studyId, d!.version, reason);
      await studiesApi.discard(studyId, d!.version, reason);
      return null;
    },
    onSuccess: (n, { action }) => {
      setReasonAction(null);
      if (n) {
        applied(n, action === 'attest' ? `Back-entry of ${n.study.studyCode} confirmed` : `${n.study.studyCode} rejected; it is a draft again`);
        return;
      }
      notifySuccess('Draft study discarded');
      void queryClient.invalidateQueries({ queryKey: studyKeys.all });
      void navigate({ to: '/studies' });
    },
    onError: notifyError,
  });

  // ---------------------------------------------------------------- approval (e-signature)
  const [approveOpen, setApproveOpen] = useState(false);
  const [comment, setComment] = useState('');
  const approve = useMutation({
    mutationFn: ({ expectedVersion, note }: { expectedVersion: number; note: string }) =>
      studiesApi.approve(studyId, expectedVersion, note || undefined),
    onSuccess: (n) =>
      applied(
        n,
        n.study.status === 'APPROVED'
          ? `${n.study.studyCode} approved and signed; its pull schedule is generated`
          : `${n.study.studyCode} reviewed and signed; a second approver must now approve it`,
      ),
    onError: (error) => {
      if (error instanceof ApiError && error.code === 'ARQ-ESG-004') {
        notifyError(new ApiError(409, error.code, 'The study changed since you started signing; review it and sign again'));
      } else {
        notifyError(error);
      }
    },
  });
  const [terminateOpen, setTerminateOpen] = useState(false);
  const [terminateReason, setTerminateReason] = useState('');
  const terminate = useMutation({
    mutationFn: ({ expectedVersion, reason }: { expectedVersion: number; reason: string }) =>
      studiesApi.terminate(studyId, expectedVersion, reason),
    onSuccess: (n) => applied(n, `${n.study.studyCode} terminated; its remaining pulls are stopped`),
    onError: notifyError,
  });
  // destruction (URS-INV-006): signed by the person destroying the units, then by the named witness
  const inventoryChanged = (next: StudyInventory, message: string) => {
    queryClient.setQueryData(studyKeys.inventory(studyId), next);
    void queryClient.invalidateQueries({ queryKey: studyKeys.study(studyId) });
    void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
    void queryClient.invalidateQueries({ queryKey: ['destructions-awaiting-witness'] });
    notifySuccess(message);
  };
  const destroy = useMutation({
    mutationFn: ({ expectedVersion, payload }: { expectedVersion: number; payload: DestroyPayload }) =>
      studiesApi.destroy(studyId, { expectedVersion, ...payload }),
    onSuccess: (next, { payload }) =>
      inventoryChanged(next, `${payload.units} units destroyed and signed; the witness signs next`),
    onError: notifyError,
  });
  const witness = useMutation({
    mutationFn: (entryId: string) => studiesApi.witnessDestruction(entryId),
    onSuccess: (next) => inventoryChanged(next, 'Destruction witnessed and signed'),
    onError: notifyError,
  });
  const signingHandled = useRef(false);
  useEffect(() => {
    if (signingHandled.current || search.signing !== '1') {
      return;
    }
    signingHandled.current = true;
    void navigate({ to: '/studies/$studyId', params: { studyId }, search: {}, replace: true });
    const any = takeAnyPendingSignature();
    if (any?.action === 'WITNESS' && any.recordType === 'INVENTORY_ENTRY' && any.payload?.studyId === studyId) {
      witness.mutate(any.recordId);
      return;
    }
    const pending = any?.recordType === 'STUDY' && any.recordId === studyId ? any : undefined;
    if (pending?.action === 'DESTROY' && pending.payload) {
      destroy.mutate({ expectedVersion: pending.expectedVersion, payload: pending.payload as unknown as DestroyPayload });
    } else if (pending?.action === 'TERMINATE') {
      terminate.mutate({ expectedVersion: pending.expectedVersion, reason: pending.comment });
    } else if (pending) {
      approve.mutate({ expectedVersion: pending.expectedVersion, note: pending.comment });
    } else {
      notifyError(new ApiError(401, 'ARQ-AUTH-REAUTH', 'The signing request expired; approve again'));
    }
  }, [search.signing, studyId]);

  // ---------------------------------------------------------------- editing a draft
  const [editOpen, setEditOpen] = useState(false);

  if (details.isPending) {
    return (
      <Center h={300}>
        <Loader />
      </Center>
    );
  }
  if (details.isError || !d) {
    return (
      <Alert color="red" title="Study not available">
        {details.error instanceof ApiError && details.error.status === 404
          ? 'This study does not exist or belongs to a site you cannot access.'
          : details.error?.message}
      </Alert>
    );
  }

  const s = d.study;
  const site = me.sites.find((x) => x.id === s.siteId);
  const canCreate = can('study.create');
  const canApprove = can('study.approve');
  const busy = submit.isPending || withReason.isPending || approve.isPending || terminate.isPending;
  const needsAttestation = d.backEntry.pastPullDates.length > 0 && !d.backEntry.attested;
  const startTermination = () => {
    rememberPendingSignature({
      recordType: 'STUDY',
      recordId: s.id,
      expectedVersion: d.version,
      comment: terminateReason.trim(),
      action: 'TERMINATE',
      createdAt: Date.now(),
    });
    goToReauth('SIGN', `/studies/${s.id}?signing=1`, { recordType: 'STUDY', recordId: s.id, recordVersion: d.version });
  };
  const iAlreadySigned = d.signatures.some(
    (x) => x.status === 'VALID' && x.signerUserId === me.userId && (x.meaning === 'REVIEWED' || x.meaning === 'APPROVED'),
  );
  const nextMeaning = d.approval.required > 1 && d.approval.collected === 0 ? 'Reviewed' : 'Approved';
  const startApproval = () => {
    rememberPendingSignature({ recordType: 'STUDY', recordId: s.id, expectedVersion: d.version, comment: comment.trim(), createdAt: Date.now() });
    goToReauth('SIGN', `/studies/${s.id}?signing=1`, { recordType: 'STUDY', recordId: s.id, recordVersion: d.version });
  };

  return (
    <Stack>
      <Group justify="space-between" align="flex-start">
        <Group wrap="nowrap" align="flex-start">
          <ThemeIcon size={38} radius="md" variant="gradient" gradient={{ from: 'arqIndigo.8', to: 'teal.6', deg: 135 }}
                     className="arq-pop arq-draw arq-tile">
            <IconStudy size={22} />
          </ThemeIcon>
          <Stack gap={2}>
            <Anchor size="xs" onClick={() => void navigate({ to: '/studies' })}>
              ← All studies
            </Anchor>
            <Group gap="sm">
              <Title order={2} fz={20} fw={650}>
                Study {s.studyCode} · lot {s.lotNumber}
              </Title>
              <StatusBadge status={s.status} />
              {d.backEntry.attested && (
                <Badge variant="light" color="grape">
                  Back-entry
                </Badge>
              )}
              {s.status === 'IN_REVIEW' && d.approval.required > 1 && (
                <Badge variant="light" color="teal">
                  {d.approval.collected} of {d.approval.required} approvals
                </Badge>
              )}
            </Group>
            <Text size="xs" c="dimmed">
              <Anchor size="xs" onClick={() => void navigate({ to: '/products/$productId', params: { productId: s.productId } })}>
                {s.productCode} · {s.productName}
              </Anchor>
              {' · '}
              {s.conditionLabel}
              {site && ` · ${site.code}`}
            </Text>
          </Stack>
        </Group>
        <Group gap="xs">
          {canCreate && (
            <Button variant="subtle" disabled={busy}
                    onClick={() => void navigate({ to: '/studies/new', search: { copyFrom: s.id } })}>
              Copy
            </Button>
          )}
          {can('study.terminate') && s.status === 'APPROVED' && (
            <Button variant="subtle" color="red" disabled={busy} loading={terminate.isPending}
                    onClick={() => {
                      setTerminateReason('');
                      setTerminateOpen(true);
                    }}>
              Terminate
            </Button>
          )}
          {canCreate && s.status === 'DRAFT' && (
            <>
              <Button variant="subtle" color="red" disabled={busy} onClick={() => setReasonAction('discard')}>
                Discard draft
              </Button>
              <Button variant="default" leftSection={<IconEdit />} disabled={busy} onClick={() => setEditOpen(true)}>
                Edit
              </Button>
              <Tooltip label="Confirm the back-entry first" disabled={!needsAttestation}>
                <Button leftSection={<IconSend />} loading={submit.isPending} disabled={busy}
                        data-disabled={needsAttestation || undefined}
                        onClick={(e) => (needsAttestation ? e.preventDefault() : submit.mutate())}>
                  Submit for approval
                </Button>
              </Tooltip>
            </>
          )}
          {canApprove && s.status === 'IN_REVIEW' && (
            <>
              <Button color="red" variant="light" leftSection={<IconReject />} disabled={busy} onClick={() => setReasonAction('reject')}>
                Reject
              </Button>
              <Tooltip label="You have already signed; a different approver must sign next" disabled={!iAlreadySigned}>
                <Button color="teal" leftSection={<IconSignature />} disabled={busy} loading={approve.isPending}
                        data-disabled={iAlreadySigned || undefined}
                        onClick={(e) => (iAlreadySigned ? e.preventDefault() : setApproveOpen(true))}>
                  {nextMeaning === 'Reviewed' ? 'Review and sign' : 'Approve'}
                </Button>
              </Tooltip>
            </>
          )}
        </Group>
      </Group>

      <Grid>
        <Grid.Col span={{ base: 12, md: 8 }}>
          <Stack>
            {d.completion && (
              <Alert color="green" title={`Completed ${formatInstant(d.completion.at, site?.timeZone)}`}>
                Every time point is completed, terminated or cancelled{d.completion.by ? ` (last by ${d.completion.by})` : ''}. Reopening an
                approved result puts the study back in progress.
              </Alert>
            )}
            {d.termination && (
              <Alert color="red" title={`Terminated ${formatInstant(d.termination.at, site?.timeZone)}`}>
                {d.termination.reason}
              </Alert>
            )}
            {needsAttestation && (
              <Alert color="grape" title="This is a back-entry">
                <Text size="sm">
                  Some pull dates are already in the past: {d.backEntry.pastPullDates.join(', ')}. Entering a study that has
                  already started needs a confirmation that it really started on {formatDay(s.onStabilityDate)} and why
                  it is entered now. The confirmation is part of what QA signs.
                </Text>
                {can('study.backentry.attest') && s.status === 'DRAFT' && (
                  <Button mt="sm" size="xs" color="grape" variant="light" disabled={busy} onClick={() => setReasonAction('attest')}>
                    Confirm back-entry
                  </Button>
                )}
              </Alert>
            )}
            {d.backEntry.attested && (
              <Alert color="grape" variant="light" title="Back-entry confirmed">
                <Text size="sm">
                  {d.backEntry.attestedBy} confirmed on{' '}
                  {d.backEntry.attestedAt ? formatInstant(d.backEntry.attestedAt, site?.timeZone) : ''}: “{d.backEntry.reason}”.
                  Pulls that were already past are marked as back-entered.
                </Text>
              </Alert>
            )}
            <Card withBorder radius="md" className="arq-fade-in">
              <Title order={5} mb="sm">
                Study
              </Title>
              <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="xs" verticalSpacing={6}>
                <Field name="Specification" value={`${s.specNumber} v${s.specVersionNo}`} />
                <Field name="Protocol" value={`${s.protocolNumber} v${s.protocolVersionNo}${s.studyType ? ` · ${label(s.studyType)}` : ''}`}
                       onClick={() => void navigate({ to: '/protocols/$protocolId', params: { protocolId: s.protocolId }, search: { v: s.protocolVersionId } })} />
                <Field name="Condition" value={s.conditionLabel} />
                <Field name="Storage location" value={d.storageLocationLabel} />
                <Field name="On-stability date" value={formatDay(s.onStabilityDate)} />
                <Field name="Reason" value={d.reasonLabel} />
                <Field name="Study length" value={d.studyLengthLabel} />
                <Field name="Units placed"
                       value={`${d.unitsPlaced + d.reserveUnits}${d.fillUnitCode ? ` ${d.fillUnitCode.toLowerCase()}` : ''} (${d.unitsPlaced} for testing + ${d.reserveUnits} reserve)`} />
                <Field name="Manufacture date" value={d.manufactureDate ? formatDay(d.manufactureDate) : '—'} />
                <Field name="Expiry date" value={d.expiryDate ? formatDay(d.expiryDate) : '—'} />
                {d.proprietaryStudyId && <Field name="Your reference" value={d.proprietaryStudyId} />}
              </SimpleGrid>
              {d.notes && (
                <Text size="sm" mt="sm">
                  <Text span c="dimmed">
                    Notes:{' '}
                  </Text>
                  {d.notes}
                </Text>
              )}
            </Card>

            {approved
              ? can('schedule.view') && (
                  <ScheduleCard studyId={s.id} studyCode={s.studyCode} data={schedule.data}
                                canChange={s.status === 'APPROVED' && can('schedule.change_date')}
                                canPull={s.status === 'APPROVED' && can('pull.perform')}
                                canExtra={s.status === 'APPROVED' && can('pull.extra')} />
                )
              : can('masterdata.view') && (
                  <PullDatePreviewCard versionId={s.protocolVersionId} revision={d.version} fixedDate={s.onStabilityDate} />
                )}

            {(approved || s.status === 'TERMINATED') && can('schedule.view') && (
              <InventoryCard studyId={s.id} studyCode={s.studyCode} studyVersion={d.version} studyStatus={s.status}
                             canReverse={can('pull.reverse')} canDestroy={can('inventory.destroy')} />
            )}

            {can('label.print') && s.status !== 'TERMINATED' && (
              <LabelsCard studyId={s.id} canReprint={can('label.reprint')} />
            )}

            <Card withBorder radius="md" className="arq-fade-in">
              <Group gap="xs" mb="sm">
                <ThemeIcon size={28} radius="md" variant="light" color="teal">
                  <IconSignature />
                </ThemeIcon>
                <Title order={5}>Electronic signatures</Title>
              </Group>
              {d.signatures.length === 0 ? (
                <Text size="sm" c="dimmed">
                  Not signed yet.
                </Text>
              ) : (
                <Stack gap="xs">
                  {d.signatures.map((x) => (
                    <SignatureLine key={x.id} signature={x} timeZone={site?.timeZone} />
                  ))}
                </Stack>
              )}
            </Card>

            {can('audit.view') && <RecordHistory recordIds={[s.id]} revision={d.version} timeZone={site?.timeZone} />}
          </Stack>
        </Grid.Col>

        <Grid.Col span={{ base: 12, md: 4 }}>
          <Card withBorder radius="md" className="arq-fade-in">
            <Text size="xs" c="dimmed" fw={600} tt="uppercase" mb="xs" style={{ letterSpacing: '0.05em' }}>
              Same lot, other conditions
            </Text>
            {d.siblings.length === 0 ? (
              <Text size="sm" c="dimmed">
                This lot was logged in under one condition.
              </Text>
            ) : (
              <Stack gap={6}>
                {d.siblings.map((x) => (
                  <Group key={x.id} justify="space-between" wrap="nowrap">
                    <div>
                      <Anchor size="sm" fw={600} onClick={() => void navigate({ to: '/studies/$studyId', params: { studyId: x.id } })}>
                        {x.studyCode}
                      </Anchor>
                      <Text size="xs" c="dimmed" lineClamp={1}>
                        {x.conditionLabel}
                      </Text>
                    </div>
                    <StatusBadge status={x.status} />
                  </Group>
                ))}
              </Stack>
            )}
          </Card>
        </Grid.Col>
      </Grid>

      <ReasonModal
        opened={reasonAction !== null}
        title={
          reasonAction === 'reject'
            ? `Reject study ${s.studyCode}`
            : reasonAction === 'attest'
              ? `Confirm the back-entry of ${s.studyCode}`
              : `Discard draft study ${s.studyCode}`
        }
        description={
          reasonAction === 'reject'
            ? 'The study goes back to draft so it can be corrected.'
            : reasonAction === 'attest'
              ? `You confirm that this study started on ${formatDay(s.onStabilityDate)} and that its past pulls happened. Say why it is entered now and where the records are.`
              : 'The draft is removed; its study ID is not reused. It stays in the audit trail.'
        }
        confirmLabel={reasonAction === 'reject' ? 'Reject' : reasonAction === 'attest' ? 'Confirm back-entry' : 'Discard'}
        busy={withReason.isPending}
        onCancel={() => setReasonAction(null)}
        onConfirm={(reason) => reasonAction && withReason.mutate({ action: reasonAction, reason })}
      />

      <Modal opened={approveOpen} onClose={() => setApproveOpen(false)} title={`Sign study ${s.studyCode}`} centered>
        <Stack>
          <Text size="sm">
            You are signing study {s.studyCode} electronically with the meaning <b>{nextMeaning}</b>.
            {nextMeaning === 'Reviewed' && ' A second, different approver signs Approved afterwards.'} When it is approved,
            its pull schedule is generated and the first pulls become due. Your signature is the legally binding equivalent
            of a handwritten signature (21 CFR Part 11). To confirm it is you, you will be asked to sign in again.
          </Text>
          <Textarea label="Comment (optional)" autosize minRows={2} value={comment} onChange={(e) => setComment(e.currentTarget.value)} />
          <Group justify="flex-end">
            <Button variant="default" onClick={() => setApproveOpen(false)}>
              Cancel
            </Button>
            <Button color="teal" leftSection={<IconSignature />} onClick={startApproval}>
              Sign in again and sign
            </Button>
          </Group>
        </Stack>
      </Modal>

      <Modal opened={terminateOpen} onClose={() => setTerminateOpen(false)} title={`Terminate study ${s.studyCode}`} centered>
        <Stack>
          <Text size="sm">
            The study stops: its remaining scheduled pulls are terminated. Pulls already made and their results stay. This
            can't be undone. You sign the termination electronically and will be asked to sign in again.
          </Text>
          <Textarea label="Reason" withAsterisk autosize minRows={2} maxLength={2000} value={terminateReason}
                    onChange={(e) => setTerminateReason(e.currentTarget.value)} />
          <Group justify="flex-end">
            <Button variant="default" onClick={() => setTerminateOpen(false)}>
              Cancel
            </Button>
            <Button color="red" leftSection={<IconSignature />} disabled={terminateReason.trim().length < 3} onClick={startTermination}>
              Sign in again and terminate
            </Button>
          </Group>
        </Stack>
      </Modal>

      <EditStudy opened={editOpen} details={d} onClose={() => setEditOpen(false)}
                 onSaved={(n) => {
                   setEditOpen(false);
                   applied(n, `Study ${n.study.studyCode} saved`);
                 }} />
    </Stack>
  );
}

function Field({ name, value, onClick }: { name: string; value: string; onClick?: () => void }) {
  return (
    <div>
      <Text size="xs" c="dimmed">
        {name}
      </Text>
      {onClick ? (
        <Anchor size="sm" onClick={onClick}>
          {value}
        </Anchor>
      ) : (
        <Text size="sm">{value}</Text>
      )}
    </div>
  );
}

/** The stored schedule of an approved study (URS-SCH-001..004): states, windows and changes with reasons. */
function ScheduleCard({
  studyId,
  studyCode,
  data,
  canChange,
  canPull,
  canExtra,
}: {
  studyId: string;
  studyCode: string;
  data?: StudySchedule;
  canChange: boolean;
  canPull: boolean;
  canExtra: boolean;
}) {
  const [extra, setExtra] = useState<ExtraPullTarget | null>(null);
  const queryClient = useQueryClient();
  const [pulling, setPulling] = useState<PullTarget[]>([]);
  const navigate = useNavigate();
  const actions = canChange || canPull || canExtra
    || (data?.timepoints ?? []).some((t) => t.status === 'IN_TESTING' || t.status === 'COMPLETED');
  const [moving, setMoving] = useState<StudyTimepoint | null>(null);
  const [cancelling, setCancelling] = useState<StudyTimepoint | null>(null);
  const [adding, setAdding] = useState(false);
  const changed = (next: StudySchedule, message: string) => {
    queryClient.setQueryData(studyKeys.schedule(studyId), next);
    void queryClient.invalidateQueries({ queryKey: studyKeys.all });
    void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
    notifySuccess(message);
  };
  const cancel = useMutation({
    mutationFn: ({ tp, reason }: { tp: StudyTimepoint; reason: string }) => studiesApi.cancelTimepoint(tp.id, tp.version, reason),
    onSuccess: (next, { tp }) => {
      setCancelling(null);
      changed(next, `${tp.label} cancelled`);
    },
    onError: notifyError,
  });

  return (
    <Card withBorder radius="md" className="arq-fade-in">
      <Group justify="space-between" align="flex-start" mb="sm" wrap="nowrap">
        <Group gap="xs" wrap="nowrap" style={{ minWidth: 0 }}>
          <ThemeIcon size={28} radius="md" variant="light" color="teal" style={{ flexShrink: 0 }}>
            <IconCalendar />
          </ThemeIcon>
          <div>
            <Title order={5}>Pull schedule</Title>
            <Text size="xs" c="dimmed">
              Generated when the study was approved{data?.algorithm ? ` (${data.algorithm})` : ''}
              {data ? `. Today at the site: ${formatDay(data.today)}.` : ''}
            </Text>
          </div>
        </Group>
        {canChange && (
          <Button size="xs" variant="light" leftSection={<IconPlus size={14} />} onClick={() => setAdding(true)}
                  style={{ flexShrink: 0 }}>
            Add time point
          </Button>
        )}
      </Group>
      {!data ? (
        <Center h={80}>
          <Loader size="sm" />
        </Center>
      ) : (
        <Table verticalSpacing={4} striped>
          <Table.Thead>
            <Table.Tr>
              <Table.Th>Time point</Table.Th>
              <Table.Th>Pull date</Table.Th>
              <Table.Th>Window</Table.Th>
              <Table.Th ta="right">Units</Table.Th>
              <Table.Th>State</Table.Th>
              {actions && <Table.Th />}
            </Table.Tr>
          </Table.Thead>
          <Table.Tbody>
            {data.timepoints.map((t) => (
              <Table.Tr key={t.id} style={t.state === 'CANCELLED' ? { opacity: 0.6 } : undefined}>
                <Table.Td>
                  <Text size="sm" fw={600} td={t.state === 'CANCELLED' ? 'line-through' : undefined}>
                    {t.label}
                  </Text>
                  {!t.fromProtocol && (
                    <Text size="xs" c="dimmed">
                      added to this study
                    </Text>
                  )}
                  {t.backEntered && (
                    <Text size="xs" c="grape">
                      back-entered
                    </Text>
                  )}
                </Table.Td>
                <Table.Td style={{ fontVariantNumeric: 'tabular-nums' }}>
                  {formatDay(t.pullDate)}
                  {t.ruleApplied === 'MANUAL' ? (
                    <Text size="xs" c="orange">
                      changed by hand (calculated {formatDay(t.calculatedDate)})
                    </Text>
                  ) : t.ruleApplied ? (
                    <Text size="xs" c="orange">
                      {formatDay(t.calculatedDate)}: {ruleText(t.ruleApplied)}
                    </Text>
                  ) : null}
                  {t.statusReason && (
                    <Text size="xs" c="dimmed" lineClamp={2}>
                      Reason: {t.statusReason}
                    </Text>
                  )}
                </Table.Td>
                <Table.Td>
                  <Text size="xs" c="dimmed" style={{ fontVariantNumeric: 'tabular-nums' }}>
                    {t.windowFrom === t.windowTo ? 'on the day' : `${formatDay(t.windowFrom)} – ${formatDay(t.windowTo)}`}
                  </Text>
                </Table.Td>
                <Table.Td ta="right">{t.unitsPlanned}</Table.Td>
                <Table.Td>
                  <StatusBadge status={t.state} />
                  {t.pulledOn && (
                    <Text size="xs" c="dimmed" mt={2}>
                      {formatDay(t.pulledOn)}
                      {t.pulledBy ? ` · ${t.pulledBy}` : ''}
                    </Text>
                  )}
                  {t.pulledOutOfWindow && (
                    <Text size="xs" c="orange">
                      pulled {t.pulledOutOfWindow.toLowerCase()}
                    </Text>
                  )}
                </Table.Td>
                {actions && (
                  <Table.Td>
                    {(t.status === 'IN_TESTING' || t.status === 'COMPLETED') && (
                      <Group justify="flex-end">
                        <Button size="compact-xs" variant="light"
                                onClick={() => void navigate({ to: '/results/$timepointId', params: { timepointId: t.id } })}>
                          Results
                        </Button>
                      </Group>
                    )}
                    {canExtra && t.status === 'PULLED' && t.pulledOn && (
                      <Group justify="flex-end">
                        <Button size="compact-xs" variant="subtle"
                                onClick={() => setExtra({ timepointId: t.id, studyId, studyCode, label: t.label,
                                  pulledOn: t.pulledOn! })}>
                          Extra pull
                        </Button>
                      </Group>
                    )}
                    {t.status === 'SCHEDULED' && (
                      <Group gap={4} wrap="nowrap" justify="flex-end">
                        {canPull && t.unitsPlanned > 0 && (
                          <Button size="compact-xs" variant="light"
                                  onClick={() => setPulling([{ timepointId: t.id, version: t.version, studyId,
                                    studyCode, label: t.label, unitsPlanned: t.unitsPlanned, windowFrom: t.windowFrom,
                                    windowTo: t.windowTo, backEntered: t.backEntered }])}>
                            Pull
                          </Button>
                        )}
                        {canChange && (
                          <>
                            <Button size="compact-xs" variant="subtle" onClick={() => setMoving(t)}>
                              Change date
                            </Button>
                            <Button size="compact-xs" variant="subtle" color="red" onClick={() => setCancelling(t)}>
                              Cancel
                            </Button>
                          </>
                        )}
                      </Group>
                    )}
                  </Table.Td>
                )}
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      )}

      <PullModal targets={pulling} today={data?.today} onClose={() => setPulling([])} />
      <ExtraPullModal target={extra} today={data?.today} onClose={() => setExtra(null)} />
      <ChangePullDate timepoint={moving} today={data?.today} onClose={() => setMoving(null)}
                      onDone={(next, tp) => {
                        setMoving(null);
                        changed(next, `${tp.label} moved`);
                      }} />
      <AddTimepoint studyId={studyId} opened={adding} onClose={() => setAdding(false)}
                    onDone={(next) => {
                      setAdding(false);
                      changed(next, 'Time point added');
                    }} />
      <ReasonModal
        opened={cancelling !== null}
        title={`Cancel ${cancelling?.label ?? ''}`}
        description="The time point stays in the schedule as cancelled; nothing is pulled for it."
        confirmLabel="Cancel time point"
        busy={cancel.isPending}
        onCancel={() => setCancelling(null)}
        onConfirm={(reason) => cancelling && cancel.mutate({ tp: cancelling, reason })}
      />
    </Card>
  );
}

function ChangePullDate({
  timepoint,
  today,
  onClose,
  onDone,
}: {
  timepoint: StudyTimepoint | null;
  today?: string;
  onClose: () => void;
  onDone: (s: StudySchedule, tp: StudyTimepoint) => void;
}) {
  const [date, setDate] = useState('');
  const [reason, setReason] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  useEffect(() => {
    if (timepoint) {
      setDate(timepoint.pullDate);
      setReason('');
      setErrors({});
    }
  }, [timepoint?.id]);
  const save = useMutation({
    mutationFn: (tp: StudyTimepoint) => studiesApi.changePullDate(tp.id, tp.version, date, reason.trim()),
    onSuccess: (next, tp) => onDone(next, tp),
    onError: (error) => {
      if (error instanceof ApiError && error.status === 400) {
        setErrors(toFormErrors(error.errors));
      }
      notifyError(error);
    },
  });
  return (
    <Modal opened={timepoint !== null} onClose={onClose} title={`Change the pull date of ${timepoint?.label ?? ''}`} centered>
      <Stack>
        <Text size="sm">
          Calculated date: {timepoint ? formatDay(timepoint.calculatedDate) : ''}. The new date must be today or later and keep
          the time points in order. The change and its reason go into the audit trail.
        </Text>
        <TextInput type="date" label="New pull date" withAsterisk value={date} min={today}
                   onChange={(e) => setDate(e.currentTarget.value)} error={errors.pullDate} />
        <Textarea label="Reason" withAsterisk autosize minRows={2} maxLength={1000} value={reason}
                  onChange={(e) => setReason(e.currentTarget.value)} error={errors.reason} />
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button loading={save.isPending} disabled={reason.trim().length < 3 || !date}
                  onClick={() => timepoint && save.mutate(timepoint)}>
            Change date
          </Button>
        </Group>
      </Stack>
    </Modal>
  );
}

function AddTimepoint({
  studyId,
  opened,
  onClose,
  onDone,
}: {
  studyId: string;
  opened: boolean;
  onClose: () => void;
  onDone: (s: StudySchedule) => void;
}) {
  const [value, setValue] = useState<number | string>('');
  const [unit, setUnit] = useState<string | null>('MONTH');
  const [units, setUnits] = useState<number | string>(0);
  const [reason, setReason] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  useEffect(() => {
    if (opened) {
      setValue('');
      setUnit('MONTH');
      setUnits(0);
      setReason('');
      setErrors({});
    }
  }, [opened]);
  const save = useMutation({
    mutationFn: () =>
      studiesApi.addTimepoint(studyId, { value: Number(value), unit: unit ?? 'MONTH', unitsPlanned: Number(units), reason: reason.trim() }),
    onSuccess: onDone,
    onError: (error) => {
      if (error instanceof ApiError && error.status === 400) {
        setErrors(toFormErrors(error.errors));
      }
      notifyError(error);
    },
  });
  return (
    <Modal opened={opened} onClose={onClose} title="Add a time point to this study" centered>
      <Stack>
        <Text size="sm">
          Only this study gets the extra pull; the protocol doesn’t change. Its date follows the site’s weekend and holiday
          rules and must not be in the past.
        </Text>
        <Group grow align="flex-start">
          <NumberInput label="Time point" withAsterisk min={0} max={10000} allowDecimal={false} allowNegative={false}
                       value={value} onChange={setValue} error={errors.value} />
          <Select label="Unit" value={unit} onChange={setUnit} error={errors.unit}
                  data={[
                    { value: 'MONTH', label: 'months' },
                    { value: 'WEEK', label: 'weeks' },
                    { value: 'DAY', label: 'days' },
                  ]} />
          <NumberInput label="Units planned" min={0} max={10000} allowDecimal={false} allowNegative={false}
                       value={units} onChange={setUnits} error={errors.unitsPlanned} />
        </Group>
        <Textarea label="Reason" withAsterisk autosize minRows={2} maxLength={1000} value={reason}
                  onChange={(e) => setReason(e.currentTarget.value)} error={errors.reason} />
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button loading={save.isPending} disabled={value === '' || reason.trim().length < 3} onClick={() => save.mutate()}>
            Add time point
          </Button>
        </Group>
      </Stack>
    </Modal>
  );
}

/** Part 11 §11.50 manifestation: printed name, date/time and meaning. */
function SignatureLine({ signature: x, timeZone }: { signature: Signature; timeZone?: string }) {
  return (
    <Group justify="space-between" wrap="nowrap">
      <Text size="sm">
        {label(x.meaning)} by <b>{x.signerName}</b> on {formatInstant(x.signedAt, timeZone)}
        {x.comment ? ` — “${x.comment}”` : ''}
      </Text>
      <StatusBadge status={x.status} />
    </Group>
  );
}

function listOptions(values: DictionaryValue[] | undefined, siteId: string, current: string) {
  return (values ?? [])
    .filter((v) => (v.status === 'ACTIVE' || v.code === current) && (v.siteId === null || v.siteId === siteId))
    .sort((a, b) => a.sortOrder - b.sortOrder || a.code.localeCompare(b.code))
    .map((v) => ({ value: v.code, label: v.label }));
}

/** Edit a DRAFT study: lot and dates, reason, length, storage location, reference, notes. */
function EditStudy({
  opened,
  details: d,
  onClose,
  onSaved,
}: {
  opened: boolean;
  details: StudyDetails;
  onClose: () => void;
  onSaved: (d: StudyDetails) => void;
}) {
  const initial = (): StudyUpdateInput => ({
    lotNumber: d.study.lotNumber,
    manufactureDate: d.manufactureDate,
    expiryDate: d.expiryDate,
    onStabilityDate: d.study.onStabilityDate,
    reasonCode: d.reasonCode,
    studyLengthCode: d.studyLengthCode,
    storageLocationCode: d.storageLocationCode,
    proprietaryStudyId: d.proprietaryStudyId,
    notes: d.notes,
  });
  const [v, setV] = useState<StudyUpdateInput>(initial);
  const [errors, setErrors] = useState<Record<string, string>>({});
  useEffect(() => {
    if (opened) {
      setV(initial());
      setErrors({});
    }
  }, [opened, d.version]);
  const reasons = useQuery({ queryKey: keys.dictionaryValues('STUDY_REASON'), queryFn: () => dictionariesApi.values('STUDY_REASON'), enabled: opened });
  const lengths = useQuery({ queryKey: keys.dictionaryValues('STUDY_LENGTH'), queryFn: () => dictionariesApi.values('STUDY_LENGTH'), enabled: opened });
  const locations = useQuery({
    queryKey: keys.dictionaryValues('STORAGE_LOCATION'),
    queryFn: () => dictionariesApi.values('STORAGE_LOCATION'),
    enabled: opened,
  });
  const save = useMutation({
    mutationFn: () => studiesApi.update(d.study.id, d.version, v),
    onSuccess: onSaved,
    onError: (error) => {
      if (error instanceof ApiError && error.status === 400) {
        setErrors(toFormErrors(error.errors));
      }
      notifyError(error);
    },
  });
  const set = (patch: Partial<StudyUpdateInput>) => setV((x) => ({ ...x, ...patch }));

  return (
    <Modal opened={opened} onClose={onClose} title={`Edit study ${d.study.studyCode}`} centered size="lg">
      <Stack>
        <SimpleGrid cols={{ base: 1, sm: 2 }}>
          <TextInput label="Lot number" withAsterisk value={v.lotNumber} maxLength={40}
                     onChange={(e) => set({ lotNumber: e.currentTarget.value })} error={errors.lotNumber} />
          <TextInput label="Your study reference" value={v.proprietaryStudyId ?? ''} maxLength={40}
                     onChange={(e) => set({ proprietaryStudyId: e.currentTarget.value || null })} error={errors.proprietaryStudyId} />
          <TextInput type="date" label="Manufacture date" value={v.manufactureDate ?? ''}
                     onChange={(e) => set({ manufactureDate: e.currentTarget.value || null })} error={errors.manufactureDate} />
          <TextInput type="date" label="Expiry date" value={v.expiryDate ?? ''}
                     onChange={(e) => set({ expiryDate: e.currentTarget.value || null })} error={errors.expiryDate} />
          <TextInput type="date" label="On-stability date" withAsterisk value={v.onStabilityDate}
                     onChange={(e) => set({ onStabilityDate: e.currentTarget.value })} error={errors.onStabilityDate} />
          <Select label="Storage location" withAsterisk value={v.storageLocationCode}
                  data={listOptions(locations.data, d.study.siteId, d.storageLocationCode)}
                  onChange={(x) => x && set({ storageLocationCode: x })} error={errors.storageLocationCode} />
          <Select label="Reason for the study" withAsterisk value={v.reasonCode}
                  data={listOptions(reasons.data, d.study.siteId, d.reasonCode)}
                  onChange={(x) => x && set({ reasonCode: x })} error={errors.reasonCode} />
          <Select label="Study length" withAsterisk value={v.studyLengthCode}
                  data={listOptions(lengths.data, d.study.siteId, d.studyLengthCode)}
                  onChange={(x) => x && set({ studyLengthCode: x })} error={errors.studyLengthCode} />
        </SimpleGrid>
        <Textarea label="Notes" autosize minRows={2} maxLength={2000} value={v.notes ?? ''}
                  onChange={(e) => set({ notes: e.currentTarget.value || null })} error={errors.notes} />
        <Text size="xs" c="dimmed">
          Product, specification and protocol are fixed. To change them, discard this draft and log the lot in again.
        </Text>
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button loading={save.isPending} onClick={() => save.mutate()}>
            Save
          </Button>
        </Group>
      </Stack>
    </Modal>
  );
}
