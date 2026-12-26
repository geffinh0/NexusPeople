import { CornerDownLeft, FilePlus2, ListPlus, MessageCircleQuestion, Search, UserPlus, type LucideIcon } from 'lucide-react'
import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import { useNavigate } from 'react-router'
import { useApi, useCan } from './api'
import { Avatar } from './botany'
import { STATUS } from './format'
import type { Area } from './nav'

interface Entry { id: string; group: string; label: string; hint?: string; icon?: LucideIcon; person?: { id: string; name: string }; to: string }
const plain = (text: string) => text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase()

/** Busca de páginas, pessoas e ações pelo teclado. As pessoas vêm da mesma consulta de Pessoas, com o acesso de quem procura. */
export function Palette({ areas, onClose }: { areas: Area[]; onClose: () => void }) {
  const can = useCan()
  const navigate = useNavigate()
  const dialog = useRef<HTMLDialogElement>(null)
  const id = useId()
  const [text, setText] = useState('')
  const [asked, setAsked] = useState('')
  const [at, setAt] = useState(0)
  useEffect(() => { const timer = setTimeout(() => setAsked(text.trim()), 180); return () => clearTimeout(timer) }, [text])
  const people = useApi<{ items: { id: string; fullName: string; position: string | null; department: string | null; status: string }[] }>('/people?q=' + encodeURIComponent(asked), can('PEOPLE_VIEW') && asked.length > 1)
  useLayoutEffect(() => {
    const el = dialog.current!, opener = document.activeElement
    el.showModal()
    return () => { el.close(); if (opener instanceof HTMLElement && opener.isConnected) opener.focus() }
  }, [])

  const actions: (false | Entry)[] = [
    can('PEOPLE_EDIT') && { id: 'a1', group: 'Ações', label: 'Cadastrar colaborador', icon: UserPlus, to: '/pessoas/nova' },
    can('TASKS_USE') && { id: 'a2', group: 'Ações', label: 'Criar tarefa', icon: ListPlus, to: '/tarefas?nova=sim' },
    can('TASKS_USE') && { id: 'a3', group: 'Ações', label: 'Fazer um pedido ao RH', icon: MessageCircleQuestion, to: '/pedidos' },
    can('IMPORTS_RUN') && { id: 'a4', group: 'Ações', label: 'Importar planilha', icon: FilePlus2, to: '/integracoes/importacoes' },
  ]
  const pages = areas.flatMap((a) => a.items.length > 1 ? a.items.map(([to, label]): Entry => ({ id: to, group: 'Páginas', label, hint: a.label, icon: a.icon, to })) : [{ id: a.to, group: 'Páginas', label: a.label, icon: a.icon, to: a.to }])
  const words = plain(text).split(/\s+/).filter(Boolean)
  const fits = (e: Entry) => words.every((w) => plain(`${e.label} ${e.hint ?? ''}`).includes(w))
  const list: Entry[] = [
    ...(text.trim().length > 1 ? people.data?.items.slice(0, 6).map((p): Entry => ({ id: p.id, group: 'Pessoas', label: p.fullName, hint: [p.position, p.department, p.status === 'ACTIVE' ? '' : STATUS[p.status]].filter(Boolean).join(', '), person: { id: p.id, name: p.fullName }, to: '/pessoas/' + p.id })) ?? [] : []),
    ...(actions.filter(Boolean) as Entry[]).filter(fits), ...pages.filter(fits),
  ]
  const chosen = Math.min(at, list.length - 1)
  const go = (e?: Entry) => { if (e) { onClose(); navigate(e.to) } }
  useEffect(() => { document.getElementById(`${id}-${chosen}`)?.scrollIntoView({ block: 'nearest' }) }, [chosen])
  return (
    <dialog ref={dialog} className="palette" aria-label="Buscar" onCancel={(e) => { e.preventDefault(); onClose() }} onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="palette-input">
        <Search size={20} strokeWidth={1.6} aria-hidden="true" />
        <input type="search" role="combobox" aria-expanded="true" aria-controls={id} aria-activedescendant={list.length ? `${id}-${chosen}` : undefined} aria-label="Buscar páginas, pessoas e ações" placeholder="Página, pessoa ou ação" autoFocus autoComplete="off" value={text}
          onChange={(e) => { setText(e.target.value); setAt(0) }}
          onKeyDown={(e) => {
            if (e.key === 'ArrowDown') setAt((chosen + 1) % list.length)
            else if (e.key === 'ArrowUp') setAt((chosen - 1 + list.length) % list.length)
            else if (e.key === 'Enter') go(list[chosen])
            else return
            e.preventDefault()
          }} />
      </div>
      <ul role="listbox" id={id} aria-label="Resultados">
        {list.map((e, i) => (
          <li key={e.id} id={`${id}-${i}`} role="option" aria-selected={i === chosen} data-group={list[i - 1]?.group !== e.group ? e.group : undefined} onMouseMove={() => setAt(i)} onClick={() => go(e)}>
            {e.person ? <Avatar {...e.person} /> : e.icon && <e.icon size={18} strokeWidth={1.6} aria-hidden="true" />}
            <span><b>{e.label}</b>{e.hint && <small>{e.hint}</small>}</span>
            {i === chosen && <CornerDownLeft size={15} aria-hidden="true" />}
          </li>
        ))}
      </ul>
      {list.length === 0 && <p className="muted" role="status">{people.isFetching || asked !== text.trim() ? 'Procurando…' : 'Nada encontrado.'}</p>}
    </dialog>
  )
}
