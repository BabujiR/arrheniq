/**
 * Turns an evaluation's input and output (whatever the algorithm) into what the screen shows: the data points and
 * fitted line with its confidence band per batch, the limits, and the key results (URS-EVA-006).
 */

export interface BandPoint {
  time: number;
  fitted: number;
  lower: number;
  upper: number;
}

export interface Series {
  batch: string;
  points: { time: number; value: number }[];
  band: BandPoint[];
  shelfLife: number | null;
}

export interface Fact {
  label: string;
  value: string;
}

export interface EvaluationView {
  series: Series[];
  lowerLimit: number | null;
  upperLimit: number | null;
  proposedShelfLife: number | null;
  facts: Fact[];
}

type Json = Record<string, unknown>;

const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);
const fmt = (v: unknown, digits = 4): string => {
  const n = num(v);
  return n === null ? '—' : Number(n.toPrecision(digits)).toString();
};
const months = (v: unknown): string => (num(v) === null ? '—' : `${fmt(v, 4)} months`);

function bandFrom(rows: unknown): BandPoint[] {
  if (!Array.isArray(rows)) {
    return [];
  }
  return rows.map((r: Json) =>
    'month' in r
      ? { time: r.month as number, fitted: r.regression as number, lower: r.lowerBand as number, upper: r.upperBand as number }
      : { time: r.time as number, fitted: r.fitted as number, lower: r.lower as number, upper: r.upper as number },
  );
}

function crossingTime(shelf: unknown): number | null {
  if (typeof shelf === 'number') {
    return shelf;
  }
  if (shelf && typeof shelf === 'object') {
    return num((shelf as Json).time);
  }
  return null;
}

export function evaluationView(input: Json, output: Json | null): EvaluationView {
  const batches = (Array.isArray(input.batches) ? input.batches : []) as Json[];
  const points = new Map(
    batches.map((b) => [String(b.id), ((b.points ?? []) as Json[]).map((p) => ({ time: p.time as number, value: p.value as number }))]),
  );
  const view: EvaluationView = {
    series: [],
    lowerLimit: num(input.lowerLimit),
    upperLimit: num(input.upperLimit),
    proposedShelfLife: null,
    facts: [],
  };
  if (!output) {
    view.series = [...points].map(([batch, pts]) => ({ batch, points: pts, band: [], shelfLife: null }));
    return view;
  }

  // q1e.shelf-life wraps the regression or poolability output in "statistics"
  const stats = (output.statistics ?? output) as Json;
  if (Array.isArray(stats.fits)) {
    for (const f of stats.fits as Json[]) {
      const batch = String(f.batch);
      view.series.push({ batch, points: points.get(batch) ?? [], band: bandFrom(f.band), shelfLife: crossingTime(f.shelfLife) });
    }
  } else if (Array.isArray(stats.batches) && 'rows' in ((stats.batches as Json[])[0] ?? {})) {
    for (const b of stats.batches as Json[]) {
      const batch = String(b.batch);
      view.series.push({ batch, points: points.get(batch) ?? [], band: bandFrom(b.rows), shelfLife: crossingTime(b.shelfLife) });
    }
  } else if (Array.isArray(stats.band)) {
    const only = batches[0];
    const batch = only ? String(only.id) : '';
    view.series.push({ batch, points: points.get(batch) ?? [], band: bandFrom(stats.band), shelfLife: crossingTime(stats.shelfLife) });
  }

  const facts = view.facts;
  if (typeof stats.model === 'string') {
    facts.push({ label: 'Model', value: stats.model.replace('_', ' ').toLowerCase() });
  }
  const tests = stats.tests as Json | undefined;
  if (tests) {
    facts.push({ label: 'Equal slopes p', value: fmt((tests.slopes as Json).p) });
    facts.push({ label: 'Equal intercepts p', value: fmt((tests.intercepts as Json).p) });
  } else if (num(stats.pSlopes) !== null) {
    facts.push({ label: 'Equal slopes p', value: fmt(stats.pSlopes) });
    facts.push({ label: 'Equal intercepts p', value: fmt(stats.pIntercepts) });
  }
  const first: Json = Array.isArray(stats.batches) ? ((stats.batches as Json[])[0] ?? {}) : {};
  if (num(stats.slope) === null && num(first.slope) !== null) {
    facts.push({ label: 'Slope', value: `${fmt(first.slope)} per month` });
    facts.push({ label: 'Intercept', value: fmt(first.intercept, 6) });
    facts.push({ label: 'R² (eSTAR)', value: fmt(first.rSquared) });
  }
  if (num(stats.slope) !== null) {
    facts.push({ label: 'Slope', value: `${fmt(stats.slope)} per month` });
    facts.push({ label: 'Intercept', value: fmt(stats.intercept, 6) });
  }
  if (num(stats.rSquared) !== null) {
    facts.push({ label: 'R²', value: fmt(stats.rSquared) });
  }
  if (typeof stats.bounds === 'string') {
    facts.push({ label: 'Confidence bound', value: `${Math.round((num(stats.confidence) ?? 0.95) * 100)} % ${stats.bounds === 'TWO_SIDED' ? 'two-sided' : 'one-sided'}` });
  }
  const estimate = output.estimate as Json | undefined;
  if (estimate) {
    const status = String(estimate.status);
    facts.push({
      label: 'Statistical estimate',
      value:
        status === 'CROSSES'
          ? `${months(estimate.time)} (${String(estimate.limit).toLowerCase()} limit${estimate.batch ? `, batch ${String(estimate.batch)}` : ''})`
          : status === 'NO_CROSSING'
            ? 'no crossing'
            : 'fails at time 0',
    });
  }
  const extrapolation = output.extrapolation as Json | undefined;
  if (extrapolation) {
    facts.push({ label: `Extrapolation limit (${String(extrapolation.rule)})`, value: months(extrapolation.maxMonths) });
  }
  if ('proposedShelfLife' in output) {
    view.proposedShelfLife = num(output.proposedShelfLife);
    facts.push({ label: 'Proposed shelf life', value: view.proposedShelfLife === null ? 'none' : `${view.proposedShelfLife} months` });
    facts.push({ label: 'Limited by', value: String(output.limitedBy).replace('_', ' ').toLowerCase() });
  } else if ('shelfLife' in stats && !('estimate' in output)) {
    const s = crossingTime(stats.shelfLife);
    view.proposedShelfLife = s;
    facts.push({ label: 'eSTAR shelf life (last month “ok”)', value: s === null ? 'none' : `${s} months` });
  }
  return view;
}
