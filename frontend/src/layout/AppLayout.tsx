import type { ReactNode } from 'react';
import {
  ActionIcon,
  AppShell,
  Avatar,
  Badge,
  Burger,
  Divider,
  Group,
  Menu,
  NavLink,
  ScrollArea,
  Stack,
  Text,
  Tooltip,
  UnstyledButton,
  em,
  useComputedColorScheme,
  useMantineColorScheme,
} from '@mantine/core';
import { useDisclosure, useLocalStorage, useMediaQuery } from '@mantine/hooks';
import { useNavigate, useRouterState } from '@tanstack/react-router';
import { useSession } from '../auth/SessionProvider';
import { logout } from '../auth/navigation';
import { Logo } from '../brand/Logo';
import { IconCalendar, IconCollapse, IconExpand, IconChart, IconFlag, IconReport, IconHome, IconReview, IconList, IconLogout, IconMoon, IconProduct, IconPull, IconSettings, IconSpec, IconStudy, IconSun, IconTest } from '../components/icons';
import { CopyrightLine } from './Footer';
import { NotificationBell } from './NotificationBell';

interface NavItem {
  to: '/' | '/studies' | '/pulls' | '/testing' | '/review' | '/flagged' | '/evaluations' | '/reports' | '/products' | '/specifications' | '/protocols' | '/test-methods' | '/lists' | '/settings/scheduling';
  label: string;
  /** shown as a tooltip, so the menu stays compact */
  description: string;
  icon: ReactNode;
  /** shown when the user holds this permission (any of them, for a list) */
  permission?: string | string[];
}

/** The menu in groups; a group without any item the user may open is left out. */
const NAV: { group: string; items: NavItem[] }[] = [
  {
    group: 'Work',
    items: [
      { to: '/', label: 'Home', description: 'Overview and your tasks', icon: <IconHome size={20} /> },
      { to: '/studies', label: 'Studies', description: 'Lots on stability, pull schedules', icon: <IconStudy size={20} />, permission: 'study.view' },
      { to: '/pulls', label: 'Pulls', description: 'Work list and calendar', icon: <IconPull size={20} />, permission: 'schedule.view' },
      { to: '/testing', label: 'Testing', description: 'Pulled samples to test', icon: <IconTest size={20} />, permission: 'result.view' },
      { to: '/review', label: 'Review', description: 'Results to review and approve', icon: <IconReview size={20} />, permission: ['result.approve.l1', 'result.approve.final'] },
      { to: '/flagged', label: 'OOS / OOT', description: 'Flagged results and their investigations', icon: <IconFlag size={20} />, permission: 'result.view' },
      { to: '/evaluations', label: 'Evaluations', description: 'Regression and shelf life, signed', icon: <IconChart size={20} />, permission: ['evaluation.run', 'evaluation.sign'] },
      { to: '/reports', label: 'Reports', description: 'Generated reports, stored and signed', icon: <IconReport size={20} />, permission: ['report.generate', 'report.sign'] },
    ],
  },
  {
    group: 'Master data',
    items: [
      { to: '/products', label: 'Products', description: 'Drug substances & products', icon: <IconProduct size={20} />, permission: 'masterdata.view' },
      { to: '/specifications', label: 'Specifications', description: 'Limits, versions, approval', icon: <IconSpec size={20} />, permission: 'masterdata.view' },
      { to: '/protocols', label: 'Protocols', description: 'Time points, test plan, units', icon: <IconCalendar size={20} />, permission: 'masterdata.view' },
      { to: '/test-methods', label: 'Test library', description: 'Methods, units, limits', icon: <IconTest size={20} />, permission: 'masterdata.view' },
    ],
  },
  {
    group: 'Administration',
    items: [
      { to: '/lists', label: 'Lists', description: 'Conditions, units, chambers, ICH templates', icon: <IconList size={20} />, permission: 'masterdata.view' },
      { to: '/settings/scheduling', label: 'Scheduling', description: 'Weekends, holidays, pull windows', icon: <IconSettings size={20} />, permission: 'config.manage' },
    ],
  },
];

function initials(name: string): string {
  return name
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((w) => w[0]!.toUpperCase())
    .join('');
}

/**
 * Header (logo, tenant, theme toggle, user menu), navigation and footer.
 * - Desktop: the menu can be collapsed to an icon rail (labels as tooltips); the choice is remembered.
 * - Phone/small window: the menu is hidden behind the burger and slides in at full width.
 */
export function AppLayout({ children }: { children: ReactNode }) {
  const { me, can } = useSession();
  const navigate = useNavigate();
  const pathname = useRouterState({ select: (s) => s.location.pathname });
  const [navOpen, { toggle: toggleNav, close: closeNav }] = useDisclosure(false);
  const { setColorScheme } = useMantineColorScheme();
  const scheme = useComputedColorScheme('light');
  const isMobile = useMediaQuery(`(max-width: ${em(767)})`) ?? false;
  const [collapsedPref, setCollapsed] = useLocalStorage<boolean>({ key: 'arq.nav.collapsed', defaultValue: false });
  const collapsed = collapsedPref && !isMobile;
  const groups = NAV.map((g) => ({ ...g, items: g.items.filter((item) => !item.permission || [item.permission].flat().some((p) => can(p))) })).filter(
    (g) => g.items.length > 0,
  );

  const isActive = (to: NavItem['to']) => (to === '/' ? pathname === '/' : pathname.startsWith(to));

  return (
    <AppShell
      header={{ height: 56 }}
      navbar={{ width: collapsed ? 76 : 250, breakpoint: 'sm', collapsed: { mobile: !navOpen } }}
      footer={{ height: 36 }}
      padding="md"
      transitionDuration={180}
    >
      <AppShell.Header>
        <Group h="100%" px="md" justify="space-between" wrap="nowrap">
          <Group gap="sm" wrap="nowrap">
            <Burger opened={navOpen} onClick={toggleNav} hiddenFrom="sm" size="sm" aria-label="Menu" />
            <UnstyledButton onClick={() => void navigate({ to: '/' })} aria-label="Home">
              <Logo size={30} />
            </UnstyledButton>
            <Badge variant="light" color="gray" visibleFrom="xs">
              {me.tenant}
            </Badge>
          </Group>
          <Group gap="xs" wrap="nowrap">
            <NotificationBell />
            <Tooltip label={scheme === 'dark' ? 'Light mode' : 'Dark mode'}>
              <ActionIcon
                variant="subtle"
                color="gray"
                size="lg"
                radius="xl"
                aria-label="Toggle colour scheme"
                onClick={() => setColorScheme(scheme === 'dark' ? 'light' : 'dark')}
                className="arq-hover-icon"
              >
                {scheme === 'dark' ? <IconSun /> : <IconMoon />}
              </ActionIcon>
            </Tooltip>
            <Menu position="bottom-end" width={240} shadow="md">
              <Menu.Target>
                <UnstyledButton aria-label="Account">
                  <Group gap={8} wrap="nowrap">
                    <Avatar color="arqIndigo" radius="xl" size={34}>
                      {initials(me.displayName)}
                    </Avatar>
                    <Text size="sm" fw={500} visibleFrom="sm">
                      {me.displayName}
                    </Text>
                  </Group>
                </UnstyledButton>
              </Menu.Target>
              <Menu.Dropdown>
                <Menu.Label>Signed in as</Menu.Label>
                <Stack gap={0} px="sm" pb="xs">
                  <Text size="sm" fw={500}>
                    {me.displayName}
                  </Text>
                  <Text size="xs" c="dimmed">
                    {me.username} · {me.tenant}
                  </Text>
                  <Text size="xs" c="dimmed">
                    Sites: {me.allSites ? 'all' : me.sites.map((s) => s.code).join(', ') || 'none'}
                  </Text>
                </Stack>
                <Menu.Divider />
                <Menu.Item leftSection={<IconLogout />} color="red" onClick={logout}>
                  Sign out
                </Menu.Item>
              </Menu.Dropdown>
            </Menu>
          </Group>
        </Group>
      </AppShell.Header>

      <AppShell.Navbar p="sm">
        {/* the items scroll when the window is short; the collapse button below always stays visible */}
        <AppShell.Section grow component={ScrollArea} type="scroll" scrollbarSize={6} mx="-sm" px="sm">
          <Stack gap={2}>
            {groups.map((g, gi) => (
              <Stack key={g.group} gap={2} mt={gi === 0 ? 0 : 'xs'}>
                {collapsed ? (
                  gi > 0 && <Divider my={4} />
                ) : (
                  <Text size="xs" c="dimmed" fw={600} tt="uppercase" px="sm" style={{ letterSpacing: '0.05em' }}>
                    {g.group}
                  </Text>
                )}
                {g.items.map((item) => (
                  <Tooltip
                    key={item.to}
                    label={collapsed ? item.label : item.description}
                    position="right"
                    withArrow
                    openDelay={collapsed ? 0 : 500}
                  >
                    <NavLink
                      label={collapsed ? null : item.label}
                      aria-label={item.label}
                      leftSection={item.icon}
                      active={isActive(item.to)}
                      className={isActive(item.to) ? 'arq-hover-icon arq-active-icon' : 'arq-hover-icon'}
                      styles={{
                        root: { borderRadius: 'var(--mantine-radius-md)', justifyContent: collapsed ? 'center' : undefined },
                        section: collapsed ? { marginInlineEnd: 0 } : undefined,
                        body: collapsed ? { display: 'none' } : undefined,
                      }}
                      onClick={() => {
                        closeNav();
                        void navigate({ to: item.to });
                      }}
                    />
                  </Tooltip>
                ))}
              </Stack>
            ))}
          </Stack>
        </AppShell.Section>
        <AppShell.Section visibleFrom="sm" pt="xs" style={{ borderTop: '1px solid var(--mantine-color-default-border)' }}>
          <Tooltip label={collapsed ? 'Expand menu' : 'Collapse menu'} position="right" withArrow>
            <NavLink
              label={collapsed ? null : 'Collapse menu'}
              aria-label={collapsed ? 'Expand menu' : 'Collapse menu'}
              leftSection={collapsed ? <IconExpand size={20} /> : <IconCollapse size={20} />}
              className="arq-hover-icon"
              c="dimmed"
              styles={{
                root: { borderRadius: 'var(--mantine-radius-md)', justifyContent: collapsed ? 'center' : undefined },
                section: collapsed ? { marginInlineEnd: 0 } : undefined,
                body: collapsed ? { display: 'none' } : undefined,
              }}
              onClick={() => setCollapsed(!collapsed)}
            />
          </Tooltip>
        </AppShell.Section>
      </AppShell.Navbar>

      {/* flex column: a page's last block (e.g. a grid) can fill the space down to the footer */}
      <AppShell.Main style={{ display: 'flex', flexDirection: 'column' }}>{children}</AppShell.Main>

      <AppShell.Footer>
        <Group h="100%" justify="center" px="md">
          <CopyrightLine />
        </Group>
      </AppShell.Footer>
    </AppShell>
  );
}
