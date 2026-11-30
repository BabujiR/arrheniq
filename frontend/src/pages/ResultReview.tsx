import { useEffect, useRef, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useSearch } from '@tanstack/react-router';
import { Alert, Badge, Button, Card, Checkbox, Group, Stack, Text, TextInput, Tooltip } from '@mantine/core';
import { ApiError } from '../api/http';
import { resultKeys, resultsApi, type Selected, type TestResult, type TimepointResults } from '../api/results';
import { studyKeys } from '../api/studies';
import { testingKeys } from '../api/testing';
import { goToReauth } from '../auth/navigation';
import { formatInstant } from '../components/format';
import { notifyError, notifySuccess } from '../components/notify';
import { ReasonModal } from '../components/ReasonModal';
import { rememberPendingSignature, takeAnyPendingSignature } from '../signing/pendingSignature';

/** What each exception means to the reviewer (URS-REV-002). */
export const EXCEPTIONS: Record<string, { label: string; color: string; hint: string }> = {
  OOS: { label: 'OOS', color: 'red', hint: 'Out of specification' },
  OOT: { label: 'OOT', color: 'grape', hint: 'Out of trend against the previous time point' },
  ALERT: { label: 'Alert', color: 'orange', hint: 'Outside the alert limits' },
  MIXED: { label: 'Mixed', color: 'orange', hint: 'Qualified replicates (e.g. <LOQ) left out of the mean' },
  NOT_TESTED: { label: 'Not tested', color: 'gray', hint: 'The test wasn’t performed; check the reason' },
  EDITED: { label: 'Edited', color: 'blue', hint: 'A replicate was changed after it was first entered (see the audit trail)' },
  REJECTED_BEFORE: { label: 'Rejected before', color: 'red', hint: 'Sent back by a reviewer earlier' },
  REOPENED: { label: 'Reopened', color: 'red', hint: 'Approved earlier, reopened for correction' },
  PULLED_EARLY: { label: 'Pulled early', color: 'yellow', hint: 'Pulled before its window' },
  PULLED_LATE: { label: 'Pulled late', color: 'yellow', hint: 'Pulled after its window' },
  BACK_ENTRY: { label: 'Back entry', color: 'grape', hint: 'Entered after the fact (attested back entry)' },
  TESTING_LATE: { label: 'Tested late', color: 'yellow', hint: 'Testing started later than the site allows after the pull' },
};

export function ExceptionBadges({ codes }: { codes: string[] }) {
  if (codes.length === 0) {
    return null;
  }
  return (
    <Group gap={4}>
      {codes.map((c) => {
        const e = EXCEPTIONS[c] ?? { label: c, color: 'gray', hint: c };
        return (
          <Tooltip key={c} label={e.hint} withArrow>
            <Badge size="sm" variant="light" color={e.color}>
              {e.label}
            </Badge>
          </Tooltip>
        );
      })}
    </Group>
  );
}

/** Which results the user can select now: level-1 review or final approval. */
export function selectable(d: TimepointResults, r: TestResult): boolean {
  return (
    (d.canReview && r.review.stage === 'AWAITING_REVIEW') || (d.canApprove && r.review.stage === 'AWAITING_APPROVAL')
  );
}

/**
 * The review bar of a time point (URS-REV-001..004): its exceptions, the selected tests, and Review / Approve
 * (each an e-signature on the time point, after re-authentication) or Reject back to the analyst with a reason.
 */
export function ReviewBar({ d, selected, setSelected }: {
  d: TimepointResults;
  selected: string[];
  setSelected: (ids: string[]) => void;
}) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const search = useSearch({ strict: false }) as { signing?: string };
  const [comment, setComment] = useState('');
  const [rejecting, setRejecting] = useState(false);
  const chosen = d.results.filter((r) => selected.includes(r.id));
  const candidates = d.results.filter((r) => selectable(d, r));
  const toReview = chosen.length > 0 && chosen.every((r) => r.review.stage === 'AWAITING_REVIEW');
  const toApprove = chosen.length > 0 && chosen.every((r) => r.review.stage === 'AWAITING_APPROVAL');
  const picks = (rows: TestResult[]): Selected[] => rows.map((r) => ({ resultId: r.id, expectedVersion: r.version }));

  const done = (next: TimepointResults, message: string) => {
    queryClient.setQueryData(resultKeys.timepoint(d.timepointId), next);
    void queryClient.invalidateQueries({ queryKey: resultKeys.review });
    void queryClient.invalidateQueries({ queryKey: testingKeys.worklist });
    void queryClient.invalidateQueries({ queryKey: studyKeys.all });
    void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
    setSelected([]);
    setComment('');
    notifySuccess(message);
  };
  const signedError = (error: Error) => {
    if (error instanceof ApiError && (error.code === 'ARQ-ESG-004' || error.status === 409)) {
      notifyError(new ApiError(409, error.code, 'The results changed since you started signing; check them and sign again'));
    } else {
      notifyError(error);
    }
  };
  const sign = useMutation({
    mutationFn: (p: { action: 'REVIEW_RESULTS' | 'APPROVE_RESULTS'; version: number; results: Selected[]; comment: string }) =>
      p.action === 'REVIEW_RESULTS'
        ? resultsApi.review(d.timepointId, p.version, p.results, p.comment || undefined)
        : resultsApi.approve(d.timepointId, p.version, p.results, p.comment || undefined),
    onSuccess: (next, p) =>
      done(next, p.action === 'REVIEW_RESULTS'
        ? `${p.results.length} ${p.results.length === 1 ? 'result' : 'results'} reviewed and signed`
        : next.status === 'COMPLETED'
          ? `Approved and signed; ${next.studyCode} ${next.label} is complete`
          : `${p.results.length} ${p.results.length === 1 ? 'result' : 'results'} approved and signed`),
    onError: signedError,
  });
  const reject = useMutation({
    mutationFn: (reason: string) => resultsApi.reject(d.timepointId, picks(chosen), reason),
    onSuccess: (next) => {
      setRejecting(false);
      done(next, `${chosen.length} ${chosen.length === 1 ? 'result' : 'results'} sent back to the analyst`);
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
    void navigate({ to: '/results/$timepointId', params: { timepointId: d.timepointId }, search: {}, replace: true });
    const p = takeAnyPendingSignature();
    if (p && p.recordType === 'STUDY_TIMEPOINT' && p.recordId === d.timepointId
        && (p.action === 'REVIEW_RESULTS' || p.action === 'APPROVE_RESULTS') && p.payload) {
      sign.mutate({ action: p.action, version: p.expectedVersion, results: p.payload.results as Selected[], comment: p.comment });
    } else {
      notifyError(new ApiError(401, 'ARQ-AUTH-REAUTH', 'The signing request expired; select the results and sign again'));
    }
  }, [search.signing, d.timepointId]);

  const startSigning = (action: 'REVIEW_RESULTS' | 'APPROVE_RESULTS') => {
    rememberPendingSignature({
      recordType: 'STUDY_TIMEPOINT',
      recordId: d.timepointId,
      expectedVersion: d.timepointVersion,
      comment: comment.trim(),
      action,
      payload: { results: picks(chosen) },
      createdAt: Date.now(),
    });
    goToReauth('SIGN', `/results/${d.timepointId}?signing=1`, {
      recordType: 'STUDY_TIMEPOINT',
      recordId: d.timepointId,
      recordVersion: d.timepointVersion,
    });
  };

  const approved = d.results.filter((r) => r.review.stage === 'APPROVED').length;
  if (candidates.length === 0 && d.exceptions.length === 0 && approved === 0) {
    return null;
  }
  return (
    <Card withBorder radius="md" bg="var(--mantine-color-default-hover)">
      <Stack gap="xs">
        <Group justify="space-between" wrap="wrap">
          <Group gap="xs">
            <Text fw={600}>Review</Text>
            <Text size="sm" c="dimmed">
              {d.approvalLevel === 'DOUBLE' ? 'level-1 review, then final approval' : 'final approval'} · {approved} /{' '}
              {d.results.length} approved
              {d.testingCompletedOn ? ` · completed ${d.testingCompletedOn}` : ''}
            </Text>
            <ExceptionBadges codes={d.exceptions} />
          </Group>
          {candidates.length > 0 && (
            <Checkbox
              label={`Select all ${candidates.length} waiting for you`}
              checked={candidates.every((r) => selected.includes(r.id))}
              indeterminate={selected.length > 0 && !candidates.every((r) => selected.includes(r.id))}
              onChange={(e) => setSelected(e.currentTarget.checked ? candidates.map((r) => r.id) : [])}
            />
          )}
        </Group>
        {candidates.length > 0 && (
          <Group gap="xs" wrap="wrap">
            <TextInput size="xs" w={320} placeholder="Comment with the signature (optional)" value={comment}
                       onChange={(e) => setComment(e.currentTarget.value)} />
            {d.canReview && (
              <Button size="xs" disabled={!toReview} loading={sign.isPending} onClick={() => startSigning('REVIEW_RESULTS')}>
                Review and sign ({toReview ? chosen.length : 0})
              </Button>
            )}
            {d.canApprove && (
              <Button size="xs" color="green" disabled={!toApprove} loading={sign.isPending}
                      onClick={() => startSigning('APPROVE_RESULTS')}>
                Approve and sign ({toApprove ? chosen.length : 0})
              </Button>
            )}
            <Button size="xs" variant="light" color="red" disabled={chosen.length === 0} onClick={() => setRejecting(true)}>
              Reject…
            </Button>
            <Text size="xs" c="dimmed">
              Signing asks for your password again; the signature covers the selected results as shown.
            </Text>
          </Group>
        )}
      </Stack>
      <ReasonModal
        opened={rejecting}
        title={`Reject ${chosen.length} ${chosen.length === 1 ? 'result' : 'results'}`}
        description="The results go back to the analyst, who is notified with your reason, corrects them and submits them again."
        confirmLabel="Reject"
        busy={reject.isPending}
        onCancel={() => setRejecting(false)}
        onConfirm={(reason) => reject.mutate(reason)}
      />
    </Card>
  );
}

/** A result's review state on its card: stage, who reviewed and approved it, exceptions, why it was sent back. */
export function ReviewLine({ d, r, selected, toggle }: {
  d: TimepointResults;
  r: TestResult;
  selected: boolean;
  toggle: () => void;
}) {
  const queryClient = useQueryClient();
  const [reopening, setReopening] = useState(false);
  const reopen = useMutation({
    mutationFn: (reason: string) => resultsApi.reopen(r.id, r.version, reason),
    onSuccess: (next) => {
      setReopening(false);
      queryClient.setQueryData(resultKeys.timepoint(d.timepointId), next);
      void queryClient.invalidateQueries({ queryKey: testingKeys.worklist });
      void queryClient.invalidateQueries({ queryKey: ['audit-history'] });
      notifySuccess(`${r.testName} reopened; the analyst corrects and submits it again`);
    },
    onError: notifyError,
  });
  const v = r.review;
  const who = [
    v.l1By && `reviewed by ${v.l1By} ${formatInstant(v.l1At!)}`,
    v.approvedBy && `approved by ${v.approvedBy} ${formatInstant(v.approvedAt!)}`,
  ].filter(Boolean).join(' · ');
  return (
    <>
      <Group gap="xs" wrap="wrap" mb={6}>
        {selectable(d, r) && <Checkbox size="xs" checked={selected} onChange={toggle} aria-label={`Select ${r.testName}`} />}
        <ExceptionBadges codes={v.exceptions} />
        {who && (
          <Text size="xs" c="dimmed">
            {who}
          </Text>
        )}
        {v.stage === 'APPROVED' && d.canReopen && (
          <Button size="compact-xs" variant="subtle" color="red" onClick={() => setReopening(true)}>
            Reopen…
          </Button>
        )}
      </Group>
      {v.stage === 'REJECTED' && v.rejectedReason && (
        <Alert color="red" variant="light" py={6} mb={6}>
          Sent back by {v.rejectedBy}: {v.rejectedReason}
        </Alert>
      )}
      {v.reopenCount > 0 && v.stage !== 'APPROVED' && v.reopenReason && (
        <Alert color="orange" variant="light" py={6} mb={6}>
          Reopened after approval: {v.reopenReason}
        </Alert>
      )}
      <ReasonModal
        opened={reopening}
        title={`Reopen ${r.testName}`}
        description="The approved result is unlocked and goes back to the analyst as a draft. It must be submitted, reviewed and approved again; the time point is back in testing."
        confirmLabel="Reopen"
        busy={reopen.isPending}
        onCancel={() => setReopening(false)}
        onConfirm={(reason) => reopen.mutate(reason)}
      />
    </>
  );
}
