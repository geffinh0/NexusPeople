import { useQueryClient } from '@tanstack/react-query'
import { useRef, useState, type ReactNode } from 'react'
import { ApiError } from './api'
import { plural } from './format'
import { Button, toast } from './ui'

export interface Target { id: string; name: string }
interface Outcome { done: number; failed: { target: Target; why: string }[]; stopped: boolean }

/**
 * Faz a mesma coisa com vários itens, um pedido por vez. Cada um passa pelas mesmas regras, permissões e auditoria de
 * quando é feito sozinho; o que não puder ser feito é listado com o motivo e não impede os outros.
 */
export function useBulk() {
  const client = useQueryClient()
  const [progress, setProgress] = useState<{ at: number; of: number }>()
  const [outcome, setOutcome] = useState<Outcome>()
  const stop = useRef(false), running = useRef(false)
  const run = async (targets: Target[], each: (t: Target) => Promise<unknown>) => {
    if (running.current) return
    running.current = true
    stop.current = false
    setOutcome(undefined)
    const result: Outcome = { done: 0, failed: [], stopped: false }
    for (const [i, target] of targets.entries()) {
      if (stop.current) { result.stopped = true; break }
      setProgress({ at: i + 1, of: targets.length })
      try { await each(target); result.done++ } catch (e) {
        result.failed.push({ target, why: e instanceof Error ? e.message : 'Não foi possível.' })
        // Sessão encerrada ou servidor fora do ar: insistir com os outros não adianta.
        if (e instanceof ApiError && (e.status === 401 || e.status === 0)) { result.stopped = true; break }
      }
    }
    running.current = false
    setProgress(undefined)
    setOutcome(result)
    await client.invalidateQueries({ predicate: (q) => q.queryKey[0] !== 'import-preview' })
    if (result.failed.length === 0 && !result.stopped) toast(`Feito em ${plural(result.done, 'item', 'itens')}.`)
    return result
  }
  return { run, busy: !!progress, progress, outcome, cancel: () => { stop.current = true }, clear: () => setOutcome(undefined) }
}

/** O que o lote está fazendo e o que não deu certo. */
export function BulkStatus({ bulk }: { bulk: ReturnType<typeof useBulk> }) {
  const { progress: p, outcome: o } = bulk
  if (p) return <div role="status" className="note"><p>{p.at} de {p.of}…</p><progress max={p.of} value={p.at} aria-label="Andamento" /><p><Button kind="quiet" onClick={bulk.cancel}>Parar aqui</Button></p></div>
  if (!o || (o.failed.length === 0 && !o.stopped)) return null
  return (
    <div role="alert" className="note note-warn">
      <p><b>{o.done > 0 ? `Feito em ${plural(o.done, 'item', 'itens')}` : 'Nada foi feito'}</b>{o.failed.length > 0 && `; não deu em ${o.failed.length}`}{o.stopped && '. O restante não foi tentado'}.</p>
      <ul>{o.failed.map((f) => <li key={f.target.id}><b>{f.target.name}</b>: {f.why}</li>)}</ul>
    </div>
  )
}

/** Itens marcados em uma lista. A seleção acompanha a pessoa de uma página para outra. */
export function useSelection() {
  const [chosen, setChosen] = useState<Map<string, string>>(new Map())
  return {
    list: [...chosen].map(([id, name]) => ({ id, name })), size: chosen.size, has: (id: string) => chosen.has(id), clear: () => setChosen(new Map()),
    toggle: (items: Target[], on: boolean) => setChosen((old) => { const next = new Map(old); items.forEach((t) => (on ? next.set(t.id, t.name) : next.delete(t.id))); return next }),
  }
}
export type Selection = ReturnType<typeof useSelection>

export const Pick = ({ selection, target }: { selection: Selection; target: Target }) =>
  <input type="checkbox" className="pick" aria-label={`Selecionar ${target.name}`} checked={selection.has(target.id)} onChange={(e) => selection.toggle([target], e.target.checked)} />

export function PickAll({ selection, targets }: { selection: Selection; targets: Target[] }) {
  const count = targets.filter((t) => selection.has(t.id)).length
  return <input type="checkbox" className="pick" aria-label="Selecionar todos desta página" ref={(el) => { if (el) el.indeterminate = count > 0 && count < targets.length }} checked={targets.length > 0 && count === targets.length} onChange={(e) => selection.toggle(targets, e.target.checked)} />
}

export function SelectionBar({ selection, label, extra, children }: { selection: Selection; label: [string, string]; extra?: ReactNode; children: ReactNode }) {
  if (selection.size === 0) return null
  return <div className="selection" role="region" aria-label="Itens selecionados"><p><b>{plural(selection.size, ...label)}</b> {extra}</p><div className="actions">{children}<Button kind="quiet" onClick={selection.clear}>Limpar seleção</Button></div></div>
}
