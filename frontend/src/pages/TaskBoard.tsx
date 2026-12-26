import { useQueryClient } from '@tanstack/react-query'
import * as m from 'motion/react-m'
import { useState } from 'react'
import { Link } from 'react-router'
import { api } from '../api'
import { Avatar } from '../botany'
import { SPRING } from '../motion'
import { toast } from '../ui'
import { Due, STATE, type TaskRow } from './Tasks'

/** Situações pelas quais uma tarefa passa. Aprovação se decide na própria tarefa, então não vai para Concluída por aqui. */
const COLUMNS = ['TODO', 'DOING', 'WAITING', 'REVIEW', 'DONE']

export function TaskBoard({ items, path, whole }: { items: TaskRow[]; path: string; whole: boolean }) {
  const client = useQueryClient()
  const [lifted, setLifted] = useState<string>()
  const [over, setOver] = useState<string>()
  const can = (t: TaskRow, to: string) => t.canOpen && !t.blocked && t.status !== to && COLUMNS.includes(t.status) && !(t.approval && to === 'DONE')
  const move = async (t: TaskRow, to: string) => {
    if (!can(t, to)) { if (t.status !== to) toast(t.blocked ? 'Esta etapa espera uma aprovação.' : t.approval ? 'Abra a tarefa para aprovar ou recusar.' : 'Esta tarefa não pode mudar por aqui.'); return }
    const place = (status: string) => client.setQueryData<{ items: TaskRow[]; total: number }>([path], (d) => d && { ...d, items: d.items.map((x) => (x.id === t.id ? { ...x, status } : x)) })
    place(to)
    try { await api('POST', `/tasks/${t.id}/status`, { status: to }); toast(`“${t.title}”: ${STATE[to]!.toLowerCase()}.`) } catch (e) { place(t.status); toast((e as Error).message) }
    client.invalidateQueries()
  }
  const dragged = items.find((t) => t.id === lifted)
  const columns = items.some((t) => t.status === 'DONE') || dragged ? COLUMNS : COLUMNS.slice(0, 4)
  return (
    <div className="flow" style={{ gridTemplateColumns: `repeat(${columns.length}, minmax(200px, 1fr))` }}>
      {columns.map((c) => {
        const list = items.filter((t) => t.status === c)
        return (
          <section key={c} aria-label={STATE[c]} data-over={over === c && !!dragged && can(dragged, c)}
            onDragOver={(e) => { if (dragged && can(dragged, c)) e.preventDefault(); if (over !== c) setOver(c) }} onDrop={(e) => { e.preventDefault(); if (dragged) void move(dragged, c); setLifted(undefined); setOver(undefined) }}>
            <h2>{STATE[c]}{whole && <span>{list.length}</span>}</h2>
            <ul>
              {list.map((t) => (
                <m.li key={t.id} layoutId={t.id} layout="position" transition={SPRING}>
                  <div className="card" draggable={t.canOpen && !t.blocked} data-lifted={lifted === t.id} onDragStart={(e) => { e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', t.id); setTimeout(() => setLifted(t.id)) }} onDragEnd={() => { setLifted(undefined); setOver(undefined) }}>
                    <Link to={'/tarefas/' + t.id} draggable={false}>{t.title}</Link>
                    {(t.process || t.employee) && <small>{[t.process, t.employee].filter(Boolean).join(', ')}</small>}
                    <footer><span><Due t={t} /></span>{t.assignee && <span title={t.assignee}><Avatar id={t.assigneeId!} name={t.assignee} /><span className="sr">{t.assignee}</span></span>}</footer>
                    {t.blocked ? <small>Espera aprovação</small> : t.canOpen && <select aria-label={`Mudar situação de ${t.title}`} value={t.status} onChange={(e) => void move(t, e.target.value)}>{COLUMNS.filter((x) => x === t.status || can(t, x)).map((x) => <option key={x} value={x}>{STATE[x]}</option>)}</select>}
                  </div>
                </m.li>
              ))}
            </ul>
          </section>
        )
      })}
    </div>
  )
}
