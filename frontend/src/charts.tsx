import { useEffect, useId, useRef, useState, type ReactNode } from 'react'
import { Link, useNavigate } from 'react-router'
import { Button } from './ui'

/* Gráficos do painel. Toda marca abre os registros que a compõem, e todo gráfico tem a mesma informação em tabela. */

export interface Series { label: string; color: string; values: (number | null)[]; to?: (index: number) => string }
type Format = (v: number) => string
const plain: Format = (v) => v.toLocaleString('pt-BR')

function useWidth() {
  const ref = useRef<HTMLDivElement>(null)
  const [width, setWidth] = useState(0)
  useEffect(() => {
    const observer = new ResizeObserver(([e]) => setWidth(e!.contentRect.width))
    observer.observe(ref.current!)
    return () => observer.disconnect()
  }, [])
  return [ref, width] as const
}

/** Escala que começa em zero e termina em um número redondo. */
function ticks(max: number, whole: boolean) {
  const raw = Math.max(max, whole ? 4 : 0.1) / 4
  const power = 10 ** Math.floor(Math.log10(raw))
  let step = [1, 2, 2.5, 5, 10].map((m) => m * power).find((s) => s >= raw)!
  if (whole) step = Math.max(1, Math.ceil(step))
  return Array.from({ length: Math.ceil(max / step || 1) + 1 }, (_, i) => +(i * step).toFixed(6))
}

export function ChartCard({ title, note, table, children }: { title: string; note?: ReactNode; table: { head: string[]; rows: (string | number)[][] }; children: ReactNode }) {
  const [asTable, setAsTable] = useState(false)
  const id = useId()
  return (
    <section className="panel chart" aria-labelledby={id}>
      <header><h2 id={id}>{title}</h2><Button kind="quiet" aria-pressed={asTable} onClick={() => setAsTable(!asTable)}>{asTable ? 'Ver gráfico' : 'Ver tabela'}</Button></header>
      {note && <p className="muted">{note}</p>}
      {asTable ? (
        <div className="table-wrap narrow"><table>
          <thead><tr>{table.head.map((h) => <th key={h}>{h}</th>)}</tr></thead>
          <tbody>{table.rows.map((r, i) => <tr key={i}>{r.map((c, j) => <td key={j}>{c}</td>)}</tr>)}</tbody>
        </table></div>
      ) : children}
    </section>
  )
}

/** Evolução no tempo: colunas para movimento, linha para nível. */
export function TimeChart({ kind, labels, series, format = plain, whole = true }: { kind: 'columns' | 'line'; labels: string[]; series: Series[]; format?: Format; whole?: boolean }) {
  const [ref, width] = useWidth()
  const navigate = useNavigate()
  const fade = useId()
  const [at, setAt] = useState<number | null>(null)
  const height = 220, top = 22, bottom = 26, left = 44
  const scale = ticks(Math.max(0, ...series.flatMap((s) => s.values.map((v) => v ?? 0))), whole)
  const max = scale[scale.length - 1]!
  const inner = Math.max(0, width - left - 8), band = inner / Math.max(1, labels.length)
  const y = (v: number) => top + (height - top - bottom) * (1 - v / max)
  const x = (i: number) => left + band * (i + 0.5)
  const bar = Math.min(18, Math.max(3, (band * 0.7) / series.length - 2))
  const every = Math.ceil(labels.length / Math.max(1, Math.floor(inner / 56)))
  const last = labels.length - 1
  const move = (d: number) => setAt((v) => Math.min(last, Math.max(0, (v ?? (d > 0 ? -1 : last + 1)) + d)))
  return (
    <div className="plot" ref={ref} onMouseLeave={() => setAt(null)}>
      {series.length > 1 && <ul className="legend">{series.map((s) => <li key={s.label}><i style={{ background: s.color }} />{s.label}</li>)}</ul>}
      <svg width={width} height={height} role="img" tabIndex={0} aria-label={`${series.map((s) => s.label).join(' e ')}, de ${labels[0]} a ${labels[last]}. Use as setas para percorrer, ou veja a tabela.`}
        onBlur={() => setAt(null)} onKeyDown={(e) => {
          if (e.key === 'ArrowRight') move(1)
          else if (e.key === 'ArrowLeft') move(-1)
          else if (e.key === 'Enter' && at !== null && series[0]!.to) navigate(series[0]!.to(at))
          else return
          e.preventDefault()
        }}>
        {scale.map((t) => <g key={t}><line x1={left} x2={width - 8} y1={y(t)} y2={y(t)} className={t === 0 ? 'axis' : 'gridline'} /><text x={left - 8} y={y(t) + 4} textAnchor="end">{format(t)}</text></g>)}
        {labels.map((l, i) => i % every === 0 && <text key={i} x={x(i)} y={height - 6} textAnchor="middle">{l}</text>)}
        {at !== null && <line x1={x(at)} x2={x(at)} y1={top} y2={height - bottom} className="cross" />}
        {kind === 'columns' && series.map((s, k) => s.values.map((v, i) => {
          if (!v) return null
          const w = bar, px = x(i) - (series.length * (w + 2) - 2) / 2 + k * (w + 2), h = y(0) - y(v), r = Math.min(4, h, w / 2)
          return <path key={k + '-' + i} className="column" style={{ animationDelay: `${Math.min(i, 24) * 22}ms` }} fill={s.color} d={`M${px},${y(0)}v${-(h - r)}q0,${-r} ${r},${-r}h${w - 2 * r}q${r},0 ${r},${r}v${h - r}z`} />
        }))}
        {kind === 'line' && series.map((s) => {
          const points = s.values.map((v, i) => (v === null ? null : [x(i), y(v)] as const))
          const end = points[last]
          return (
            <g key={s.label}>
              <defs><linearGradient id={fade} x1="0" x2="0" y1="0" y2="1"><stop offset="0" stopColor={s.color} stopOpacity=".28" /><stop offset="1" stopColor={s.color} stopOpacity="0" /></linearGradient></defs>
              {series.length === 1 && points.every(Boolean) && points.length > 1 && <path className="under" fill={`url(#${fade})`} d={`M${points[0]![0]},${y(0)}${points.map((p) => `L${p![0]},${p![1]}`).join('')}L${points[last]![0]},${y(0)}z`} />}
              <path className="stroke" pathLength={1} fill="none" stroke={s.color} strokeWidth="2.200" strokeLinejoin="round" strokeLinecap="round" d={points.map((p, i) => p && `${i === 0 || !points[i - 1] ? 'M' : 'L'}${p[0]},${p[1]}`).filter(Boolean).join('')} />
              {end && <><circle cx={end[0]} cy={end[1]} r="4" fill={s.color} className="ring" /><text className="end" x={Math.min(end[0], width - 6)} y={end[1] - 10} textAnchor="end">{format(s.values[last]!)}</text></>}
              {at !== null && points[at] && <circle cx={points[at]![0]} cy={points[at]![1]} r="4" fill={s.color} className="ring" />}
            </g>
          )
        })}
        {labels.map((_, i) => <rect key={i} x={left + band * i} y={top} width={band} height={height - top - bottom} fill="transparent" onMouseEnter={() => setAt(i)} style={{ cursor: series[0]!.to ? 'pointer' : undefined }}
          onClick={(e) => { const box = e.currentTarget.getBoundingClientRect(); const s = series[Math.min(series.length - 1, Math.floor(((e.clientX - box.left) / box.width) * series.length))]!; if (s.to) navigate(s.to(i)) }} />)}
      </svg>
      {at !== null && (
        <div className="tip" role="status" style={{ left: Math.min(Math.max(x(at), 90), width - 90) }}>
          <b>{labels[at]}</b>{series.map((s) => <span key={s.label}><i style={{ background: s.color }} />{s.label}: <strong>{s.values[at] === null ? 'sem dados' : format(s.values[at]!)}</strong></span>)}
        </div>
      )}
    </div>
  )
}

/** Comparação entre categorias. As que não cabem vão para a tabela. */
export function BarList({ items, format = plain, limit = 8 }: { items: { id: string; name: string; value: number; to?: string; hint?: string }[]; format?: Format; limit?: number }) {
  const max = Math.max(...items.map((i) => i.value), 0) || 1
  return (
    <>
      <ul className="bars">
        {items.slice(0, limit).map((i, n) => {
          const body = <><span className="bar-name">{i.name}</span><span className="bar-track"><i style={{ width: `calc((100% - 72px) * ${i.value / max})` }} /><b>{format(i.value)}</b></span></>
          return <li key={i.id} title={i.hint} style={{ '--i': n } as React.CSSProperties}>{i.to ? <Link to={i.to}>{body}</Link> : <div>{body}</div>}</li>
        })}
      </ul>
      {items.length > limit && <p className="muted">Mais {items.length - limit} na tabela.</p>}
    </>
  )
}
