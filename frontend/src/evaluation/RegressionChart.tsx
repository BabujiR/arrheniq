import { useMemo, useState, type MouseEvent } from 'react';
import { Group, Paper, Text, useComputedColorScheme } from '@mantine/core';
import type { Series } from './view';

/**
 * The regression chart of an evaluation (URS-EVA-006), drawn as SVG: each batch's results (dots), fitted line and
 * confidence band, the specification limits (dashed) and the proposed shelf life (dotted). Batches take the
 * categorical colours in a fixed order; a legend names them; hovering shows the values at that month.
 */

// validated categorical palette (dataviz reference instance), light and dark steps
const LIGHT = ['#257de0', '#f47230', '#00b894', '#f2a600', '#ee7fac', '#008a17', '#6a4ce2', '#ec4647'];
const DARK = ['#338ced', '#e76624', '#00a888', '#d28e05', '#e24d8b', '#0aac23', '#9887ef', '#eb6263'];

const W = 720;
const H = 360;
const M = { top: 16, right: 24, bottom: 40, left: 56 };

function ticks(min: number, max: number, count = 6): number[] {
  const span = max - min || 1;
  const raw = span / count;
  const pow = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 2.5, 5, 10].map((f) => f * pow).find((s) => s >= raw) ?? raw;
  const out: number[] = [];
  for (let t = Math.ceil(min / step) * step; t <= max + step * 1e-9; t += step) {
    out.push(Number(t.toPrecision(10)));
  }
  return out;
}

interface Props {
  series: Series[];
  lowerLimit: number | null;
  upperLimit: number | null;
  shelfLife: number | null;
  unit?: string | null;
}

export function RegressionChart({ series, lowerLimit, upperLimit, shelfLife, unit }: Props) {
  const dark = useComputedColorScheme('light') === 'dark';
  const colors = dark ? DARK : LIGHT;
  const ink = dark ? '#9c9c9c' : '#666666';
  const grid = dark ? '#2c2c2c' : '#ececec';
  const surface = dark ? '#191919' : '#ffffff';
  const [hover, setHover] = useState<number | null>(null);

  const scale = useMemo(() => {
    const xs = [0, ...series.flatMap((s) => [...s.points.map((p) => p.time), ...s.band.map((b) => b.time)])];
    if (shelfLife !== null) {
      xs.push(shelfLife);
    }
    const ys = series.flatMap((s) => [...s.points.map((p) => p.value), ...s.band.flatMap((b) => [b.lower, b.upper])]);
    for (const l of [lowerLimit, upperLimit]) {
      if (l !== null) {
        ys.push(l);
      }
    }
    const xMax = Math.max(...xs, 1);
    let yMin = Math.min(...ys);
    let yMax = Math.max(...ys);
    if (!Number.isFinite(yMin)) {
      yMin = 0;
      yMax = 1;
    }
    const pad = (yMax - yMin || Math.abs(yMax) || 1) * 0.08;
    yMin -= pad;
    yMax += pad;
    const x = (v: number) => M.left + (v / xMax) * (W - M.left - M.right);
    const y = (v: number) => M.top + ((yMax - v) / (yMax - yMin)) * (H - M.top - M.bottom);
    return { x, y, xMax, yMin, yMax, xTicks: ticks(0, xMax), yTicks: ticks(yMin, yMax, 5) };
  }, [series, lowerLimit, upperLimit, shelfLife]);
  const { x, y } = scale;

  const months = useMemo(
    () => [...new Set(series.flatMap((s) => [...s.band.map((b) => b.time), ...s.points.map((p) => p.time)]))].sort((a, b) => a - b),
    [series],
  );
  const onMove = (e: MouseEvent<SVGRectElement>) => {
    const box = e.currentTarget.getBoundingClientRect();
    const px = M.left + ((e.clientX - box.left) / box.width) * (W - M.left - M.right);
    let best: number | null = null;
    for (const m of months) {
      if (best === null || Math.abs(x(m) - px) < Math.abs(x(best) - px)) {
        best = m;
      }
    }
    setHover(best);
  };

  const fmt = (v: number) => Number(v.toPrecision(5)).toString();
  const limit = (v: number | null, name: string) =>
    v === null ? null : (
      <g>
        <line x1={M.left} x2={W - M.right} y1={y(v)} y2={y(v)} stroke={ink} strokeWidth={1.5} strokeDasharray="6 4" />
        <text x={W - M.right - 4} y={y(v) - 5} textAnchor="end" fontSize={11} fill={ink}>
          {name} {fmt(v)}
        </text>
      </g>
    );

  return (
    <div style={{ position: 'relative' }}>
      <svg viewBox={`0 0 ${W} ${H}`} width="100%" role="img" aria-label="Regression of the results over time with confidence bands">
        <rect x={0} y={0} width={W} height={H} fill={surface} rx={8} />
        {scale.yTicks.map((t) => (
          <g key={`y${t}`}>
            <line x1={M.left} x2={W - M.right} y1={y(t)} y2={y(t)} stroke={grid} />
            <text x={M.left - 8} y={y(t) + 4} textAnchor="end" fontSize={11} fill={ink}>
              {fmt(t)}
            </text>
          </g>
        ))}
        {scale.xTicks.map((t) => (
          <text key={`x${t}`} x={x(t)} y={H - M.bottom + 18} textAnchor="middle" fontSize={11} fill={ink}>
            {fmt(t)}
          </text>
        ))}
        <line x1={M.left} x2={W - M.right} y1={H - M.bottom} y2={H - M.bottom} stroke={ink} />
        <text x={(M.left + W - M.right) / 2} y={H - 6} textAnchor="middle" fontSize={11} fill={ink}>
          Time (months)
        </text>
        <text transform={`translate(14 ${(M.top + H - M.bottom) / 2}) rotate(-90)`} textAnchor="middle" fontSize={11} fill={ink}>
          {unit ? `Result (${unit})` : 'Result'}
        </text>

        {series.map((s, i) =>
          s.band.length > 1 ? (
            <path
              key={`band-${s.batch}`}
              d={`M${s.band.map((b) => `${x(b.time)},${y(b.upper)}`).join('L')}L${[...s.band]
                .reverse()
                .map((b) => `${x(b.time)},${y(b.lower)}`)
                .join('L')}Z`}
              fill={colors[i % colors.length]}
              fillOpacity={0.12}
              stroke="none"
            />
          ) : null,
        )}
        {limit(lowerLimit, 'Lower limit')}
        {limit(upperLimit, 'Upper limit')}
        {shelfLife !== null && (
          <g>
            <line x1={x(shelfLife)} x2={x(shelfLife)} y1={M.top} y2={H - M.bottom} stroke={ink} strokeWidth={1.5} strokeDasharray="2 3" />
            <text x={x(shelfLife) + 4} y={M.top + 12} fontSize={11} fill={ink}>
              Shelf life {fmt(shelfLife)} m
            </text>
          </g>
        )}
        {series.map((s, i) => {
          const c = colors[i % colors.length];
          return (
            <g key={s.batch}>
              {s.band.length > 1 && (
                <>
                  <polyline points={s.band.map((b) => `${x(b.time)},${y(b.fitted)}`).join(' ')} fill="none" stroke={c} strokeWidth={2} />
                  <polyline points={s.band.map((b) => `${x(b.time)},${y(b.lower)}`).join(' ')} fill="none" stroke={c} strokeWidth={1} strokeOpacity={0.6} />
                  <polyline points={s.band.map((b) => `${x(b.time)},${y(b.upper)}`).join(' ')} fill="none" stroke={c} strokeWidth={1} strokeOpacity={0.6} />
                </>
              )}
              {s.points.map((p, k) => (
                <circle key={k} cx={x(p.time)} cy={y(p.value)} r={4.5} fill={c} stroke={surface} strokeWidth={2} />
              ))}
            </g>
          );
        })}
        {hover !== null && (
          <line x1={x(hover)} x2={x(hover)} y1={M.top} y2={H - M.bottom} stroke={ink} strokeOpacity={0.5} />
        )}
        <rect
          x={M.left}
          y={M.top}
          width={W - M.left - M.right}
          height={H - M.top - M.bottom}
          fill="transparent"
          onMouseMove={onMove}
          onMouseLeave={() => setHover(null)}
        />
      </svg>
      {hover !== null && (
        <Paper
          withBorder
          shadow="sm"
          p={8}
          style={{
            position: 'absolute',
            top: 8,
            left: `${Math.min(70, (x(hover) / W) * 100 + 2)}%`,
            pointerEvents: 'none',
            minWidth: 180,
          }}
        >
          <Text size="xs" fw={600}>
            Month {fmt(hover)}
          </Text>
          {series.map((s, i) => {
            const b = s.band.find((r) => r.time === hover);
            const pts = s.points.filter((p) => p.time === hover);
            if (!b && pts.length === 0) {
              return null;
            }
            return (
              <Group key={s.batch} gap={6} wrap="nowrap">
                <span style={{ width: 8, height: 8, borderRadius: 4, background: colors[i % colors.length], flexShrink: 0 }} />
                <Text size="xs">
                  {s.batch}: {pts.map((p) => fmt(p.value)).join(', ')}
                  {b ? `${pts.length ? ' · ' : ''}fit ${fmt(b.fitted)} [${fmt(b.lower)} – ${fmt(b.upper)}]` : ''}
                </Text>
              </Group>
            );
          })}
        </Paper>
      )}
      {series.length > 1 && (
        <Group gap="md" mt={6} justify="center">
          {series.map((s, i) => (
            <Group key={s.batch} gap={6} wrap="nowrap">
              <span style={{ width: 10, height: 10, borderRadius: 5, background: colors[i % colors.length] }} />
              <Text size="xs">Batch {s.batch}</Text>
            </Group>
          ))}
        </Group>
      )}
    </div>
  );
}
