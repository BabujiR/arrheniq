import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert,
  Badge,
  Button,
  Card,
  CloseButton,
  Group,
  NumberInput,
  Select,
  SimpleGrid,
  Stack,
  Text,
  Textarea,
  TextInput,
  Title,
} from '@mantine/core';
import { ApiError } from '../api/http';
import { schedulingApi, type DateRule } from '../api/scheduling';
import type { SiteScheduling } from '../api/types';
import { toFormErrors } from '../components/formErrors';
import { IconCalendar } from '../components/icons';
import { notifyError, notifySuccess } from '../components/notify';
import { PageHeader } from '../components/PageHeader';
import { formatDay } from '../scheduling/pullDates';

const RULES = [
  { value: 'LEAVE', label: 'Keep the date' },
  { value: 'MOVE_BEFORE', label: 'Move to the previous working day' },
  { value: 'MOVE_AFTER', label: 'Move to the next working day' },
];

const settingsKey = ['scheduling-settings'] as const;

/**
 * Per-site scheduling settings (URS-SCH-002, URS-TEN-003): weekend and holiday rules, pull window, holiday
 * calendar. For tenant administrators. Changes apply to schedules generated afterwards.
 */
export function SchedulingSettingsPage() {
  const sites = useQuery({ queryKey: settingsKey, queryFn: () => schedulingApi.settings() });
  const [siteId, setSiteId] = useState<string | null>(null);
  useEffect(() => {
    if (!siteId && sites.data?.length) {
      setSiteId(sites.data[0]!.siteId);
    }
  }, [sites.data]);
  const site = sites.data?.find((s) => s.siteId === siteId);

  return (
    <>
      <PageHeader
        icon={<IconCalendar size={24} />}
        title="Scheduling settings"
        description="How each site's pull dates are calculated. Changes apply to schedules generated from now on."
        actions={
          (sites.data?.length ?? 0) > 1 ? (
            <Select w={260} value={siteId} onChange={setSiteId}
                    data={(sites.data ?? []).map((s) => ({ value: s.siteId, label: `${s.siteCode} · ${s.siteName}` }))} />
          ) : undefined
        }
      />
      {sites.isError ? (
        <Alert color="red">{sites.error.message}</Alert>
      ) : !site ? (
        <Text c="dimmed">{sites.isPending ? 'Loading…' : 'No site to configure.'}</Text>
      ) : (
        <SiteForm key={`${site.siteId}-${site.version}`} site={site} />
      )}
    </>
  );
}

function SiteForm({ site }: { site: SiteScheduling }) {
  const queryClient = useQueryClient();
  const [saturday, setSaturday] = useState<DateRule>(site.saturdayRule);
  const [sunday, setSunday] = useState<DateRule>(site.sundayRule);
  const [holiday, setHoliday] = useState<DateRule>(site.holidayRule);
  const [windowDays, setWindowDays] = useState<number | string>(site.pullWindowDays);
  const [holidays, setHolidays] = useState<string[]>(site.holidays);
  const [newHoliday, setNewHoliday] = useState('');
  const [reason, setReason] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});

  const dirty =
    saturday !== site.saturdayRule ||
    sunday !== site.sundayRule ||
    holiday !== site.holidayRule ||
    Number(windowDays) !== site.pullWindowDays ||
    holidays.join() !== site.holidays.join();

  const save = useMutation({
    mutationFn: () =>
      schedulingApi.updateSettings(site.siteId, {
        expectedVersion: site.version,
        saturdayRule: saturday,
        sundayRule: sunday,
        holidayRule: holiday,
        pullWindowDays: Number(windowDays),
        holidays,
        reason: reason.trim() || null,
      }),
    onSuccess: (saved) => {
      queryClient.setQueryData<SiteScheduling[]>(settingsKey, (all) => all?.map((s) => (s.siteId === saved.siteId ? saved : s)));
      notifySuccess(`Scheduling settings of ${saved.siteCode} saved`);
    },
    onError: (error) => {
      if (error instanceof ApiError && error.status === 400) {
        setErrors(toFormErrors(error.errors));
      }
      notifyError(error);
    },
  });

  const addHoliday = () => {
    if (newHoliday && !holidays.includes(newHoliday)) {
      setHolidays([...holidays, newHoliday].sort());
    }
    setNewHoliday('');
  };
  const own = (key: string) =>
    site.siteOverrides.includes(key) ? (
      <Badge size="xs" variant="light" color="teal">
        site setting
      </Badge>
    ) : (
      <Badge size="xs" variant="light" color="gray">
        tenant default
      </Badge>
    );
  const years = [...new Set(holidays.map((d) => d.slice(0, 4)))];

  return (
    <Stack maw={900}>
      <Card withBorder radius="md">
        <Title order={5}>Weekends and holidays</Title>
        <Text size="xs" c="dimmed" mb="sm">
          A pull date on a Saturday, a Sunday or a site holiday is kept or moved. A moved date always lands on a working
          day (Monday to Friday, not a holiday). Time zone: {site.timeZone}.
        </Text>
        <SimpleGrid cols={{ base: 1, sm: 3 }}>
          <Select label={<Group gap={6}>Saturday {own('scheduling.saturday_rule')}</Group>} data={RULES} value={saturday}
                  onChange={(v) => v && setSaturday(v as DateRule)} error={errors.saturdayRule} />
          <Select label={<Group gap={6}>Sunday {own('scheduling.sunday_rule')}</Group>} data={RULES} value={sunday}
                  onChange={(v) => v && setSunday(v as DateRule)} error={errors.sundayRule} />
          <Select label={<Group gap={6}>Site holiday {own('scheduling.holiday_rule')}</Group>} data={RULES} value={holiday}
                  onChange={(v) => v && setHoliday(v as DateRule)} error={errors.holidayRule} />
        </SimpleGrid>
        <NumberInput mt="md" w={260} label={<Group gap={6}>Pull window (± days) {own('scheduling.pull_window_days')}</Group>}
                     description="A pull is on time from this many days before to this many days after its date"
                     inputWrapperOrder={['label', 'input', 'description', 'error']}
                     min={0} max={60} allowDecimal={false} allowNegative={false} value={windowDays} onChange={setWindowDays}
                     error={errors.pullWindowDays} />
      </Card>

      <Card withBorder radius="md">
        <Title order={5}>Holiday calendar</Title>
        <Text size="xs" c="dimmed" mb="sm">
          Days the site doesn't pull samples. {holidays.length} {holidays.length === 1 ? 'day' : 'days'} listed.
        </Text>
        <Group align="flex-end" mb="sm">
          <TextInput type="date" label="Add a holiday" value={newHoliday} onChange={(e) => setNewHoliday(e.currentTarget.value)} />
          <Button variant="light" disabled={!newHoliday} onClick={addHoliday}>
            Add
          </Button>
        </Group>
        {errors.holidays && (
          <Text size="xs" c="red" mb="xs">
            {errors.holidays}
          </Text>
        )}
        {holidays.length === 0 ? (
          <Text size="sm" c="dimmed">
            No holidays yet.
          </Text>
        ) : (
          <Stack gap="xs">
            {years.map((y) => (
              <div key={y}>
                <Text size="xs" fw={600} c="dimmed" mb={4}>
                  {y}
                </Text>
                <Group gap={6}>
                  {holidays
                    .filter((d) => d.startsWith(y))
                    .map((d) => (
                      <Badge key={d} variant="outline" color="gray" size="lg" tt="none" pr={4}
                             rightSection={<CloseButton size="xs" aria-label={`Remove ${d}`}
                                                        onClick={() => setHolidays(holidays.filter((x) => x !== d))} />}>
                        {formatDay(d)}
                      </Badge>
                    ))}
                </Group>
              </div>
            ))}
          </Stack>
        )}
      </Card>

      <Card withBorder radius="md">
        <Textarea label="Reason for the change (optional)" autosize minRows={2} maxLength={1000} value={reason}
                  onChange={(e) => setReason(e.currentTarget.value)} error={errors.reason} />
        <Text size="xs" c="dimmed" mt="xs">
          Studies already approved keep their pull dates. To move a date in an existing study, change it on the study's schedule.
        </Text>
        <Group justify="flex-end" mt="sm">
          <Button loading={save.isPending} disabled={!dirty} onClick={() => save.mutate()}>
            Save settings
          </Button>
        </Group>
      </Card>
    </Stack>
  );
}
