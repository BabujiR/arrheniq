import { describe, expect, it } from 'vitest';
import type { PullItem } from '../api/types';
import { addDays, addMonths, isWeekend, monthGrid, outOfWindow, pullsCsv, weekStart, weekTitle, type PullTarget } from './pullCalendar';

describe('pull calendar dates', () => {
  it('starts weeks on Monday', () => {
    expect(weekStart('2026-11-29')).toBe('2026-11-23'); // Sunday
    expect(weekStart('2026-11-30')).toBe('2026-11-30'); // Monday
    expect(weekStart('2026-12-02')).toBe('2026-11-30');
  });

  it('adds days and months across year ends', () => {
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01');
    expect(addDays('2027-03-01', -1)).toBe('2027-02-28');
    expect(addMonths('2026-12-15', 1)).toBe('2027-01-01');
    expect(addMonths('2027-01-31', -1)).toBe('2026-12-01');
  });

  it('knows weekends', () => {
    expect(isWeekend('2026-11-28')).toBe(true);
    expect(isWeekend('2026-11-29')).toBe(true);
    expect(isWeekend('2026-11-30')).toBe(false);
  });

  it('covers a month with whole weeks', () => {
    const grid = monthGrid('2026-12-10');
    expect(grid[0]![0]).toBe('2026-11-30');
    expect(grid.at(-1)![6]).toBe('2027-01-03');
    expect(grid.flat()).toContain('2026-12-31');
    expect(grid.every((w) => w.length === 7)).toBe(true);
    expect(monthGrid('2027-02-01')).toHaveLength(4); // Feb 2027 starts on a Monday
  });

  it('titles a week', () => {
    expect(weekTitle('2026-11-30')).toBe('Mon 30 Nov – Sun 6 Dec 2026');
  });
});

describe('pullsCsv', () => {
  it('quotes values that need it', () => {
    const pull: PullItem = {
      timepointId: 't', version: 0, studyId: 's', studyCode: '260001', siteId: 'x', siteCode: 'NJ', productCode: 'PAR-500',
      productName: 'Paracetamol, 500 mg', lotNumber: 'P-2611', conditionLabel: '25 °C / 60 % RH',
      storageLocationCode: 'CH-01', storageLocationLabel: 'Chamber 1', label: '3M', pullDate: '2026-12-01',
      windowFrom: '2026-11-28', windowTo: '2026-12-04', unitsPlanned: 3, state: 'DUE', ruleApplied: null,
      siteToday: '2026-11-30',
    };
    const csv = pullsCsv([pull]).split('\n');
    expect(csv[0]).toBe('Pull date,Window from,Window to,State,Study,Site,Product,Lot,Condition,Chamber,Time point,Units');
    expect(csv[1]).toBe('2026-12-01,2026-11-28,2026-12-04,DUE,260001,NJ,"PAR-500 Paracetamol, 500 mg",P-2611,25 °C / 60 % RH,CH-01,3M,3');
  });
});

describe('outOfWindow', () => {
  const t: PullTarget = {
    timepointId: 't', version: 0, studyId: 's', studyCode: '260001', label: '3M', unitsPlanned: 3,
    windowFrom: '2026-11-27', windowTo: '2026-12-03', backEntered: false,
  };
  it('is null inside the window, both ends included', () => {
    expect(outOfWindow(t, '2026-11-27')).toBeNull();
    expect(outOfWindow(t, '2026-12-03')).toBeNull();
  });
  it('flags early and late', () => {
    expect(outOfWindow(t, '2026-11-26')).toBe('EARLY');
    expect(outOfWindow(t, '2026-12-04')).toBe('LATE');
  });
  it('never flags a back-entered pull', () => {
    expect(outOfWindow({ ...t, backEntered: true }, '2027-01-01')).toBeNull();
  });
});
