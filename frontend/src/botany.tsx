import { useMemo } from 'react'

/* Gravuras em traço fino, desenhadas por regra: cada área da plataforma tem a sua planta. */

const n = (v: number) => v.toFixed(1)
type Point = [number, number]
const along = ([x, y]: Point, angle: number, length: number): Point => [x + Math.cos(angle) * length, y + Math.sin(angle) * length]
const at = (a: Point, c: Point, b: Point, t: number): Point => [0, 1].map((i) => (1 - t) ** 2 * a[i]! + 2 * t * (1 - t) * c[i]! + t * t * b[i]!) as Point
const slope = (a: Point, c: Point, b: Point, t: number) => Math.atan2(2 * (1 - t) * (c[1] - a[1]) + 2 * t * (b[1] - c[1]), 2 * (1 - t) * (c[0] - a[0]) + 2 * t * (b[0] - c[0]))
const curve = (a: Point, c: Point, b: Point) => `M${n(a[0])} ${n(a[1])}Q${n(c[0])} ${n(c[1])} ${n(b[0])} ${n(b[1])}`

/** Folha fechada, com nervura central. */
function leaf(from: Point, angle: number, length: number, width: number, veins = 0) {
  const tip = along(from, angle, length), l = along(along(from, angle, length * .42), angle - Math.PI / 2, width), r = along(along(from, angle, length * .42), angle + Math.PI / 2, width)
  let d = `M${n(from[0])} ${n(from[1])}Q${n(l[0])} ${n(l[1])} ${n(tip[0])} ${n(tip[1])}Q${n(r[0])} ${n(r[1])} ${n(from[0])} ${n(from[1])}`
  if (veins) {
    d += `L${n(tip[0])} ${n(tip[1])}`
    for (let i = 1; i <= veins; i++) for (const side of [-1, 1]) {
      const t = i / (veins + 1), base = along(from, angle, length * t * .92), end = along(base, angle + side * .7, width * .8 * Math.sin(Math.PI * (t * .8 + .15)))
      d += `M${n(base[0])} ${n(base[1])}L${n(end[0])} ${n(end[1])}`
    }
  }
  return d
}

/** Fronde: folíolos que diminuem até a ponta. */
function fern(a: Point, c: Point, b: Point, reach: number, count = 26) {
  let d = curve(a, c, b)
  for (let i = 1; i < count; i++) {
    const t = i / count, p = at(a, c, b, t), way = slope(a, c, b, t), length = reach * Math.sin(Math.PI * (.12 + t * .86)) ** .8
    for (const side of [-1, 1]) {
      const angle = way + side * (1.15 - t * .35), tip = along(p, angle, length), mid = along(along(p, angle, length * .5), way, length * .08)
      d += curve(p, mid, tip)
      const lobes = Math.floor(length / 4.2)
      for (let k = 1; k < lobes; k++) for (const s of [-1, 1]) {
        const rest = 1 - k / lobes, size = 2 + reach * .13 * rest ** .7 * (length / reach)
        d += leaf(at(p, mid, tip, k / lobes), angle + s * 1.12, size, size * .3)
      }
    }
  }
  return d
}

/** Broto enrolado, com os folíolos ainda fechados por fora da espiral. */
function fiddlehead(root: Point, heart: Point, radius: number) {
  const spiral: Point[] = [], turns = 2.4
  for (let i = 0; i <= 90; i++) { const t = i / 90, angle = Math.PI - t * turns * Math.PI * 2; spiral.push(along(heart, -angle, radius * (1 - t) ** .85 + 1)) }
  let d = curve(root, [spiral[0]![0] - 4, (root[1] + heart[1]) / 2], spiral[0]!) + spiral.map((p, i) => `${i ? 'L' : 'M'}${n(p[0])} ${n(p[1])}`).join('')
  for (let i = 0; i < 62; i += 3) { const p = spiral[i]!, out = Math.atan2(p[1] - heart[1], p[0] - heart[0]); d += leaf(p, out + .35, radius * .34 * (1 - i / 90), radius * .08) }
  return d
}

function branch(a: Point, c: Point, b: Point, size: number, count: number, veins = 5) {
  let d = curve(a, c, b)
  for (let i = 1; i <= count; i++) {
    const t = i / (count + .4), p = at(a, c, b, t), side = i % 2 ? 1 : -1
    d += leaf(p, slope(a, c, b, t) + side * .85, size * (1.1 - t * .45), size * .27 * (1.1 - t * .45), veins)
  }
  return d + leaf(b, slope(a, c, b, 1), size * .6, size * .15, veins)
}

/** Umbela: hastes que partem de um ponto, em proporção exata. */
function umbel(root: Point, heart: Point, radius: number, rays: number) {
  let d = curve(root, [root[0] + 8, (root[1] + heart[1]) / 2], heart)
  for (let i = 0; i < rays; i++) {
    const angle = -Math.PI + (Math.PI * (i + .5)) / rays, end = along(heart, angle, radius)
    d += `M${n(heart[0])} ${n(heart[1])}L${n(end[0])} ${n(end[1])}`
    for (let k = 0; k < 7; k++) { const e = along(end, angle - 1.2 + k * .4, radius * .2); d += `M${n(end[0])} ${n(end[1])}L${n(e[0])} ${n(e[1])}m-1.6 0a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0-3.2 0` }
  }
  return d
}

function roots(heart: Point, reach: number) {
  let d = ''
  for (let i = 0; i < 9; i++) {
    const angle = .25 + i * .33, end = along(heart, angle, reach * (.75 + (i % 3) * .14)), mid = along(along(heart, angle, reach * .4), angle + Math.PI / 2, i % 2 ? 16 : -16)
    d += curve(heart, mid, end)
    for (const t of [.45, .62, .8]) { const p = at(heart, mid, end, t), w = slope(heart, mid, end, t); for (const s of [-1, 1]) { const e = along(p, w + s * .7, reach * .2 * (1.1 - t)); d += curve(p, along(p, w + s * .3, reach * .1), e) } }
  }
  return d
}

const PLANT = {
  copa: () => branch([10, 190], [150, 150], [270, 40], 62, 9) + branch([150, 150], [220, 150], [300, 130], 40, 5),
  samambaia: () => fern([60, 215], [120, 40], [312, 46], 66, 24) + fiddlehead([40, 215], [44, 112], 21),
  ramo: () => branch([20, 180], [130, 60], [300, 70], 74, 8, 7),
  umbela: () => umbel([200, 210], [180, 120], 86, 11) + umbel([240, 210], [270, 90], 48, 7),
  raiz: () => roots([170, 20], 170),
  broto: () => curve([160, 210], [150, 150], [165, 95]) + leaf([158, 140], -2.5, 78, 24, 6) + leaf([161, 118], -.55, 88, 26, 7) + leaf([165, 95], -1.5, 58, 14, 5) + fiddlehead([166, 210], [214, 150], 13),
}
export type Plant = keyof typeof PLANT

const AREA: [RegExp, Plant][] = [[/^\/$/, 'copa'], [/^\/(pessoas|vagas|candidatos)/, 'samambaia'], [/^\/relatorios/, 'umbela'], [/^\/integracoes/, 'raiz'], [/^\/(tarefas|processos|calendario|pedidos|equipe|modelos|automacoes)/, 'ramo'], [/^\/(administracao|plataforma|conta)/, 'umbela']]
export const plantOf = (path: string): Plant => AREA.find(([r]) => r.test(path))?.[1] ?? 'broto'

export function Engraving({ plant, className = '' }: { plant: Plant; className?: string }) {
  const d = useMemo(PLANT[plant], [plant])
  return <svg className={'engraving ' + className} viewBox="0 0 320 210" aria-hidden="true"><path key={plant} d={d} pathLength={1} /></svg>
}

/** Medalhão com as iniciais. A folha e o tom vêm do identificador, então cada pessoa tem sempre o mesmo. */
export function Avatar({ id, name, large }: { id: string; name: string; large?: boolean }) {
  let hash = 7
  for (const c of id) hash = (hash * 33 + c.charCodeAt(0)) >>> 0
  const words = name.replace(/[^\p{L}\s]/gu, ' ').trim().split(/\s+/), initials = ((words[0]?.[0] ?? '') + (words.length > 1 ? words[words.length - 1]![0] : '')).toUpperCase()
  const turn = hash % 360, d = useMemo(() => [0, 1, 2].map((i) => leaf([20, 20], (turn + i * 52) * Math.PI / 180, 25, 6.5, 4)).join(''), [turn])
  return <span className={large ? 'avatar large' : 'avatar'} data-tone={hash % 5} aria-hidden="true"><svg viewBox="0 0 40 40"><path d={d} /></svg>{initials}</span>
}
