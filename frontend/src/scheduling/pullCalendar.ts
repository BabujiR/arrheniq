import type { PullItem } from '../api/types';

/**
 * Calendar arithmetic on plain dates (yyyy-mm-dd) for the pull work list. Everything is done in UTC so a date never
 * shifts with the browser's time zone. Weeks start on Monday (ISO 8601).
 */
function parse(iso: string): Date {
  const [y, m, d] = iso.split('-').map(Number);
  return new Date(Date.UTC(y!, m! - 1, d!));
}

function format(date: Date): string {
  return date.toISOString().slice(0, 10);
}

export function addDays(iso: string, days: number): string {
  const d = parse(iso);
  d.setUTCDate(d.getUTCDate() + days);
  return format(d);
}

/** 1 = Monday … 7 = Sunday */
export function isoWeekday(iso: string): number {
  return ((parse(iso).getUTCDay() + 6) % 7) + 1;
}

export function isWeekend(iso: string): boolean {
  return isoWeekday(iso) >= 6;
}

/** The Monday on or before the date. */
export function weekStart(iso: string): string {
  return addDays(iso, 1 - isoWeekday(iso));
}

/** The first of the next (or, with -1, previous) month. */
export function addMonths(iso: string, months: number): string {
  const d = parse(iso);
  return format(new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + months, 1)));
}

export function monthStart(iso: string): string {
  return addMonths(iso, 0);
}

/** The weeks (Monday to Sunday) that cover the month of the date: 4 to 6 rows of 7 days. */
export function monthGrid(iso: string): string[][] {
  const first = monthStart(iso);
  const last = addDays(addMonths(iso, 1), -1);
  const weeks: string[][] = [];
  for (let day = weekStart(first); day <= last; day = addDays(day, 7)) {
    weeks.push(Array.from({ length: 7 }, (_, i) => addDays(day, i)));
  }
  return weeks;
}

/** "Mon 30 Nov – Sun 6 Dec 2026" */
export function weekTitle(from: string): string {
  const to = addDays(from, 6);
  const short = new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' });
  const long = new Intl.DateTimeFormat('en-GB', {
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  });
  return `${short.format(parse(from)).replace(',', '')} – ${long.format(parse(to)).replace(',', '')}`;
}

/** "December 2026" */
export function monthTitle(iso: string): string {
  return new Intl.DateTimeFormat('en-GB', { month: 'long', year: 'numeric', timeZone: 'UTC' }).format(parse(iso));
}

function cell(value: string | number): string {
  const s = String(value);
  return /[",\n;]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
}

/** The work list as CSV (comma separated, quoted where needed), in the order shown. */
export function pullsCsv(pulls: PullItem[]): string {
  const header = ['Pull date', 'Window from', 'Window to', 'State', 'Study', 'Site', 'Product', 'Lot', 'Condition',
    'Chamber', 'Time point', 'Units'];
  const rows = pulls.map((p) => [p.pullDate, p.windowFrom, p.windowTo, p.state, p.studyCode, p.siteCode,
    `${p.productCode} ${p.productName}`, p.lotNumber, p.conditionLabel, p.storageLocationCode, p.label, p.unitsPlanned]);
  return [header, ...rows].map((r) => r.map(cell).join(',')).join('\n') + '\n';
}

/** A scheduled time point to pull, as the work list or the study's schedule shows it. */
export interface PullTarget {
  timepointId: string;
  version: number;
  studyId: string;
  studyCode: string;
  label: string;
  unitsPlanned: number;
  windowFrom: string;
  windowTo: string;
  /** back-entered pulls (URS-STU-007) are exempt from the window check */
  backEntered: boolean;
}

/** EARLY / LATE for a pull on `date` (yyyy-mm-dd), or null inside the window, for back-entered pulls or no date. */
export function outOfWindow(t: PullTarget, date: string): 'EARLY' | 'LATE' | null {
  if (t.backEntered || !date) {
    return null;
  }
  return date < t.windowFrom ? 'EARLY' : date > t.windowTo ? 'LATE' : null;
}
