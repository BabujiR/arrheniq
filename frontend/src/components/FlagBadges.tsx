import { Badge, Group, Tooltip } from '@mantine/core';

export const FLAG_COLORS = { OOS: 'red', ALERT: 'orange', OOT: 'grape' } as const;

const LABELS = {
  OOS: 'Out of specification',
  ALERT: 'Outside the alert limits',
  OOT: 'Out of trend: changed more than allowed since the previous time point',
} as const;

/** The OOS / alert / OOT badges of a result, with why it was flagged as the tooltip (URS-RES-005). */
export function FlagBadges({ oos, alert, oot, reason, size = 'md' }: {
  oos: boolean;
  alert: boolean;
  oot: boolean;
  reason?: string | null;
  size?: 'sm' | 'md';
}) {
  const flags = (['OOS', 'ALERT', 'OOT'] as const).filter((f) => ({ OOS: oos, ALERT: alert, OOT: oot })[f]);
  if (flags.length === 0) {
    return null;
  }
  return (
    <Group gap={4} wrap="nowrap">
      {flags.map((f) => (
        <Tooltip key={f} label={reason || LABELS[f]} withArrow multiline maw={360}>
          <Badge color={FLAG_COLORS[f]} variant="filled" size={size}>
            {f === 'ALERT' ? 'Alert' : f}
          </Badge>
        </Tooltip>
      ))}
    </Group>
  );
}
