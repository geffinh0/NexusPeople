import { useEffect, useRef, useState, type ReactNode } from 'react'
import type { Spot } from './scene/canopy'
import { useCalm, usePrefs } from './prefs'

interface Handle { highlight: (id: string | null) => void; dispose: () => void }
type Build<D> = (canvas: HTMLCanvasElement, data: D, on: { hover: (id: string | null) => void; pick: (id: string) => void; spots: (list: Spot[]) => void; ready: () => void }) => Handle

let able: boolean | undefined
/** Placa de vídeo disponível. Sem ela, fica o que a cena mostraria em texto e gravura. */
const webgl = () => able ??= (() => { try { const gl = document.createElement('canvas').getContext('webgl2'); gl?.getExtension('WEBGL_lose_context')?.loseContext(); return !!gl } catch { return false } })()

export interface Label { id: string; content: ReactNode }

/** Cena 3D carregada só quando aparece na tela. As legendas são HTML comum: funcionam por teclado e por leitor de tela. */
export function Scene<D>({ load, data, fallback, labels = [], onPick, className = '' }: { load: () => Promise<{ default: Build<D> }>; data: D; fallback?: ReactNode; labels?: Label[]; onPick?: (id: string) => void; className?: string }) {
  const box = useRef<HTMLDivElement>(null), tags = useRef(new Map<string, HTMLElement>()), handle = useRef<Handle | null>(null), pick = useRef(onPick)
  const [ready, setReady] = useState<'sim' | 'espera' | 'nao'>(() => (webgl() ? 'espera' : 'nao')), [over, setOver] = useState<string | null>(null)
  const { theme } = usePrefs(), quiet = useCalm(), key = JSON.stringify(data)
  pick.current = onPick
  useEffect(() => {
    if (!webgl()) return
    let gone = false, canvas: HTMLCanvasElement | undefined
    const spots = (list: Spot[]) => {
      setReady('sim')
      const width = box.current?.clientWidth ?? 0, taken: { x: number; y: number; w: number }[] = []
      for (const s of list) {
        const tag = tags.current.get(s.id)
        if (!tag) continue
        const w = tag.offsetWidth, h = tag.offsetHeight, x = Math.min(width - w / 2 - 4, Math.max(w / 2 + 4, s.x)), hidden = taken.some((t) => Math.abs(t.x - x) < (t.w + w) / 2 + 6 && Math.abs(t.y - s.y) < h + 4)
        tag.style.transform = `translate(${Math.round(x - w / 2)}px, ${Math.round(s.y - h / 2)}px)`
        tag.dataset.hidden = String(hidden)
        if (!hidden) taken.push({ x, y: s.y, w })
      }
    }
    const watch = new IntersectionObserver(([e]) => {
      if (!e!.isIntersecting) return
      watch.disconnect()
      load().then(({ default: build }) => {
        if (gone) return
        canvas = document.createElement('canvas')
        canvas.setAttribute('aria-hidden', 'true')
        box.current!.prepend(canvas)
        canvas.addEventListener('webglcontextlost', () => { if (!gone) setReady('nao') })
        handle.current = build(canvas, data, { hover: setOver, pick: (id) => pick.current?.(id), spots, ready: () => setReady('sim') })
      }).catch(() => { canvas?.remove(); if (!gone) setReady('nao') })
    }, { rootMargin: '120px' })
    watch.observe(box.current!)
    return () => { gone = true; watch.disconnect(); handle.current?.dispose(); handle.current = null; canvas?.remove(); setReady('espera'); setOver(null) }
  }, [key, theme, quiet])
  return (
    <div ref={box} className={`scene ${className}`} data-ready={ready}>
      {ready !== 'sim' && fallback}
      {labels.map(({ id, content }) => (
        <div key={id} className="scene-tag" data-over={over === id} ref={(el) => { if (el) tags.current.set(id, el); else tags.current.delete(id) }}
          onMouseEnter={() => handle.current?.highlight(id)} onMouseLeave={() => handle.current?.highlight(null)} onFocus={() => handle.current?.highlight(id)} onBlur={() => handle.current?.highlight(null)}>{content}</div>
      ))}
    </div>
  )
}
