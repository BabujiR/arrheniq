import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRouter } from '@tanstack/react-router';
import { ActionIcon, Badge, Box, Button, Group, Indicator, Popover, ScrollArea, Stack, Text, Tooltip, UnstyledButton } from '@mantine/core';
import { notificationKeys, notificationsApi, type Inbox, type NotificationItem } from '../api/notifications';
import { formatInstant } from '../components/format';
import { IconBell } from '../components/icons';

const COLORS: Record<string, string> = {
  PULL_DUE: 'yellow',
  PULL_OVERDUE: 'red',
  RESULT_OOS: 'red',
  RESULT_OOT: 'grape',
  RESULT_REJECTED: 'red',
  RESULT_REOPENED: 'orange',
  REVIEW_L1: 'yellow',
  REVIEW_FINAL: 'lime',
};
const KIND: Record<string, string> = {
  PULL_DUE: 'due',
  PULL_OVERDUE: 'overdue',
  TESTING_NOT_STARTED: 'testing',
  TESTING_NOT_COMPLETED: 'testing',
  RESULT_OOS: 'OOS',
  RESULT_OOT: 'OOT',
  RESULT_REJECTED: 'rejected',
  RESULT_REOPENED: 'reopened',
  REVIEW_L1: 'review',
  REVIEW_FINAL: 'approve',
};

/**
 * The bell (URS-SCH-006): unread count, the latest reminders, and links to them. Checked every minute; opening a
 * reminder marks it read.
 */
export function NotificationBell() {
  const queryClient = useQueryClient();
  const router = useRouter();
  const inbox = useQuery({
    queryKey: notificationKeys.inbox,
    queryFn: () => notificationsApi.mine(),
    refetchInterval: 60_000,
  });
  const update = (next: Inbox) => queryClient.setQueryData(notificationKeys.inbox, next);
  const read = useMutation({ mutationFn: (id: string) => notificationsApi.read(id), onSuccess: update });
  const readAll = useMutation({ mutationFn: () => notificationsApi.readAll(), onSuccess: update });
  const unread = inbox.data?.unread ?? 0;
  const open = (n: NotificationItem) => {
    if (!n.readAt) {
      read.mutate(n.id);
    }
    void router.history.push(n.link || '/pulls');
  };

  return (
    <Popover position="bottom-end" width={380} shadow="md">
      <Popover.Target>
        <Tooltip label={unread > 0 ? `${unread} unread` : 'Notifications'}>
          <Indicator label={unread > 99 ? '99+' : unread} size={16} color="red" disabled={unread === 0} offset={6}>
            <ActionIcon variant="subtle" color="gray" size="lg" radius="xl" aria-label="Notifications"
                        className="arq-hover-icon">
              <IconBell />
            </ActionIcon>
          </Indicator>
        </Tooltip>
      </Popover.Target>
      <Popover.Dropdown p={0}>
        <Group justify="space-between" px="sm" py={8}>
          <Text fw={600} size="sm">
            Notifications
          </Text>
          <Button size="compact-xs" variant="subtle" disabled={unread === 0} loading={readAll.isPending}
                  onClick={() => readAll.mutate()}>
            Mark all as read
          </Button>
        </Group>
        <ScrollArea.Autosize mah={420}>
          {(inbox.data?.items ?? []).length === 0 ? (
            <Text size="sm" c="dimmed" px="sm" pb="sm">
              Nothing yet. Pull reminders appear here.
            </Text>
          ) : (
            <Stack gap={0}>
              {inbox.data!.items.map((n) => (
                <UnstyledButton key={n.id} onClick={() => open(n)} className="arq-card-link" px="sm" py={8}
                                style={{ borderTop: '1px solid var(--mantine-color-default-border)' }}>
                  <Group justify="space-between" wrap="nowrap" align="flex-start" gap="xs">
                    <Box style={{ minWidth: 0 }}>
                      <Text size="sm" fw={n.readAt ? 400 : 600} lineClamp={1}>
                        {n.title}
                      </Text>
                      <Text size="xs" c="dimmed" lineClamp={2}>
                        {n.detail}
                      </Text>
                      <Text size="xs" c="dimmed">
                        {formatInstant(n.createdAt)}
                      </Text>
                    </Box>
                    <Badge size="xs" variant={n.readAt ? 'outline' : 'light'} color={COLORS[n.kind] ?? 'gray'}
                           style={{ flexShrink: 0 }}>
                      {KIND[n.kind] ?? n.kind.toLowerCase()}
                    </Badge>
                  </Group>
                </UnstyledButton>
              ))}
            </Stack>
          )}
        </ScrollArea.Autosize>
      </Popover.Dropdown>
    </Popover>
  );
}
