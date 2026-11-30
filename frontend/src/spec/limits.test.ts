import { describe, expect, it } from 'vitest';
import type { SpecTest } from '../api/types';
import { alertText, compareVersions, limitText, ootText, replicateText } from './limits';

const assay: SpecTest = {
  testMethodId: 'a',
  testCode: 'ASSAY',
  testStatus: 'ACTIVE',
  sortOrder: 10,
  displayName: 'Assay',
  resultsFormat: 'NUMERIC',
  unitCode: '%LC',
  replicates: 2,
  decimals: 1,
  lowerLimit: 90,
  upperLimit: 110,
  textLimit: null,
  alertLower: 92,
  alertUpper: null,
  trendable: true,
  varianceLowerPct: null,
  varianceUpperPct: null,
  replicateLower: null,
  replicateUpper: null,
};

describe('limitText', () => {
  it('writes two-sided, one-sided, text and report-only criteria', () => {
    expect(limitText(assay)).toBe('90.0 – 110.0 %LC');
    expect(limitText({ ...assay, upperLimit: null, unitCode: '%' })).toBe('NLT 90.0 %');
    expect(limitText({ ...assay, lowerLimit: null, upperLimit: 0.5, unitCode: '%' })).toBe('NMT 0.5 %');
    expect(limitText({ ...assay, lowerLimit: null, upperLimit: null })).toBe('Report');
    expect(limitText({ ...assay, resultsFormat: 'TEXT', textLimit: 'Conforms' })).toBe('Conforms');
    expect(alertText(assay)).toBe('≥ 92.0');
    expect(limitText({ ...assay, decimals: 2, lowerLimit: null, upperLimit: 0.2 })).toBe('NMT 0.20 %LC');
    expect(limitText({ ...assay, decimals: null })).toBe('90 – 110 %LC');
  });
});

describe('compareVersions', () => {
  it('finds added, removed and changed tests', () => {
    const dissolution: SpecTest = { ...assay, testMethodId: 'd', testCode: 'DISS', lowerLimit: 80, upperLimit: null };
    const water: SpecTest = { ...assay, testMethodId: 'w', testCode: 'KF', lowerLimit: null, upperLimit: 0.5 };
    const changes = compareVersions([assay, dissolution], [{ ...assay, upperLimit: 105 }, water]);
    expect([...changes.added]).toEqual(['w']);
    expect(changes.removed.map((t) => t.testCode)).toEqual(['DISS']);
    expect([...(changes.changed.get('a') ?? [])]).toEqual(['upperLimit']);
  });
});

describe('ootText and replicateText', () => {
  it('writes the OOT variance and replicate limits of a specification test', () => {
    expect(ootText(assay)).toBe('');
    expect(ootText({ varianceLowerPct: 2, varianceUpperPct: 1.5 })).toBe('fall ≥ 2 % · rise ≥ 1.5 %');
    expect(replicateText({ ...assay, replicateLower: 75, replicateUpper: 125 })).toBe('each 75.0 – 125.0');
    expect(replicateText({ replicateLower: 75, replicateUpper: null })).toBe('each ≥ 75');
    expect(replicateText(assay)).toBe('');
  });

  it('highlights a changed OOT variance', () => {
    const changes = compareVersions([assay], [{ ...assay, varianceLowerPct: 2 }]);
    expect([...(changes.changed.get('a') ?? [])]).toEqual(['varianceLowerPct']);
  });
});
