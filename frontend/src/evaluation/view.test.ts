import { describe, expect, it } from 'vitest';
import { evaluationView } from './view';

const input = {
  batches: [
    { id: 'A', points: [{ time: 0, value: 100 }, { time: 3, value: 99 }] },
    { id: 'B', points: [{ time: 0, value: 101 }, { time: 3, value: 99.5 }] },
  ],
  lowerLimit: 95,
  upperLimit: 105,
};

describe('evaluationView', () => {
  it('reads a Q1E shelf-life evaluation with poolability', () => {
    const v = evaluationView(input, {
      statistics: {
        model: 'COMMON_SLOPE',
        tests: { slopes: { p: 0.71 }, intercepts: { p: 0.02 } },
        bounds: 'TWO_SIDED',
        confidence: 0.95,
        fits: [
          { batch: 'A', band: [{ time: 0, fitted: 100, lower: 99, upper: 101 }], shelfLife: { status: 'CROSSES', time: 30.5 } },
          { batch: 'B', band: [{ time: 0, fitted: 101, lower: 100, upper: 102 }], shelfLife: { status: 'CROSSES', time: 34 } },
        ],
      },
      estimate: { status: 'CROSSES', time: 30.5, limit: 'LOWER', batch: 'A' },
      extrapolation: { rule: 'A6', maxMonths: 15 },
      proposedShelfLife: 12,
      limitedBy: 'EXTRAPOLATION_LIMIT',
    });
    expect(v.series.map((s) => [s.batch, s.points.length, s.band.length, s.shelfLife])).toEqual([
      ['A', 2, 1, 30.5],
      ['B', 2, 1, 34],
    ]);
    expect(v.proposedShelfLife).toBe(12);
    expect(v.lowerLimit).toBe(95);
    expect(v.facts.find((f) => f.label === 'Model')?.value).toBe('common slope');
    expect(v.facts.find((f) => f.label === 'Extrapolation limit (A6)')?.value).toBe('15 months');
    expect(v.facts.find((f) => f.label === 'Confidence bound')?.value).toBe('95 % two-sided');
  });

  it('reads an eSTAR parity evaluation', () => {
    const v = evaluationView(
      { batches: input.batches.slice(0, 1), lowerLimit: 95 },
      {
        batches: [{ batch: 'A', slope: -0.13, intercept: 100.2, rSquared: 0.99, shelfLife: 37,
                    rows: [{ month: 0, regression: 100.2, lowerBand: 100, upperBand: 100.4, okFlag: 'ok' }] }],
        shelfLife: 37,
        t: 2.1,
      },
    );
    expect(v.series[0]?.band).toEqual([{ time: 0, fitted: 100.2, lower: 100, upper: 100.4 }]);
    expect(v.proposedShelfLife).toBe(37);
    expect(v.facts.some((f) => f.label.startsWith('eSTAR shelf life'))).toBe(true);
  });

  it('shows the data of a failed evaluation', () => {
    const v = evaluationView(input, null);
    expect(v.series.map((s) => s.band.length)).toEqual([0, 0]);
    expect(v.series[1]?.points).toHaveLength(2);
  });
});
