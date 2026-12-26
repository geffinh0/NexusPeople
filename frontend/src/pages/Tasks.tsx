import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { Kanban, List } from 'lucide-react'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate, useParams } from 'react-router'
import { useAddress } from '../params'
import { api, ApiError, useApi, useCan, useSave, useSession } from '../api'
import { ago, formatDate, formatDateTime, plural, today } from '../format'
import { Button, CheckList, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, Status } from '../ui'
import { Avatar } from '../botany'
import { Count } from '../motion'
import { BulkStatus, Pick, PickAll, SelectionBar, useBulk, useSelection, type Selection } from '../bulk'
import { useDraft } from '../draft'
import { TaskBoard } from './TaskBoard'
import { DocumentsPanel, useCategories } from './Documents'
import { PersonPicker } from './People'

export interface TaskRow {
  id: string; title: string; status: string; priority: string; dueOn: string | null; overdue: boolean; approval: boolean; decision: string | null; blocked: boolean
  assigneeId: string | null; assignee: string | null; employeeId: string | null; employee: string | null; processId: string | null; process: string | null; step: number | null
  items: number; itemsDone: number; canOpen: boolean
}
interface Item { text: string; done: boolean }
interface Detail {
  task: TaskRow; description: string; recurrence: string; createdBy: string; creator: string; createdAt: string; participants: string[]; items: Item[]
  events: { kind: string; body: string; actor: string; createdAt: string }[]; canEdit: boolean; canWork: boolean; canDecide: boolean; ownRequest: boolean; covering: boolean
  process: { template: string | null; startedBy: string; starter: string | null; fields: Record<string, string>; hidden: number; openBefore: string[] } | null
}
interface ProcessRow {
  id: string; name: string; templateId: string | null; template: string | null; status: string; employeeId: string | null; employee: string | null; starter: string | null; startedAt: string; finishedAt: string | null
  steps: number; done: number; nextDue: string | null; overdue: boolean
}
interface Step { title: string; description: string; days: number; assigneeId: string | null; approval: boolean; anchor: 'START' | 'HIRED_ON' | 'TERMINATED_ON'; strict?: boolean }
export interface CustomField { label: string; required: boolean; restricted: boolean }
interface Template { id: string; name: string; description: string; active: boolean; steps: Step[]; fields: CustomField[]; requestAssigneeId: string | null; requiredDocuments: string[] }
interface User { id: string; name: string; decides: boolean }
interface Said { kind: string; body: string; actor: string; createdAt: string }

export const STATE: Record<string, string> = { TODO: 'Não iniciada', DOING: 'Em andamento', WAITING: 'Aguardando terceiros', REVIEW: 'Em revisão', DONE: 'Concluída', CANCELLED: 'Cancelada' }
const PRIORITY: Record<string, string> = { LOW: 'Baixa', NORMAL: 'Normal', HIGH: 'Alta', URGENT: 'Urgente' }
const RECURRENCE: Record<string, string> = { NONE: 'Não se repete', WEEKLY: 'Toda semana', MONTHLY: 'Todo mês', YEARLY: 'Todo ano' }
const PROCESS: Record<string, string> = { OPEN: 'Em andamento', DONE: 'Concluído', REJECTED: 'Recusado', CANCELLED: 'Cancelado' }
const EVENT: Record<string, string> = { CREATED: 'criou a tarefa', EDITED: 'alterou a tarefa', APPROVED: 'aprovou', REJECTED: 'recusou' }

const useUsers = () => useApi<User[]>('/tasks/people')
const tone = (t: TaskRow) => (t.decision === 'REJECTED' || t.overdue ? 'warn' : t.status === 'DONE' ? 'ok' : t.status === 'DOING' || t.status === 'REVIEW' ? 'ok' : 'off')
const label = (t: TaskRow) => (t.decision === 'APPROVED' ? 'Aprovada' : t.decision === 'REJECTED' ? 'Recusada' : t.blocked && t.status === 'TODO' ? 'Espera aprovação' : STATE[t.status])
export const Due = ({ t }: { t: Pick<TaskRow, 'dueOn' | 'overdue'> }) => t.dueOn ? <span className={t.overdue ? 'late' : ''}>{formatDate(t.dueOn)}{t.overdue && ' · atrasada'}</span> : <>Sem prazo</>

export function TaskTable({ items, selection }: { items: TaskRow[]; selection?: Selection }) {
  const name = (t: TaskRow) => ({ id: t.id, name: t.title + (t.employee ? `, ${t.employee}` : '') })
  return (
    <div className="table-wrap">
      <table>
        <thead><tr>{selection && <th className="pick-cell"><PickAll selection={selection} targets={items.map(name)} /></th>}<th>Tarefa</th><th>Responsável</th><th>Prazo</th><th>Prioridade</th><th>Situação</th></tr></thead>
        <tbody>
          {items.map((t) => (
            <tr key={t.id}>
              {selection && <td className="pick-cell"><Pick selection={selection} target={name(t)} /></td>}
              <td><Link to={'/tarefas/' + t.id}><b>{t.title}</b></Link><small>{[t.process, t.employee, t.items > 0 && `${t.itemsDone} de ${t.items} subtarefas`].filter(Boolean).join(' · ')}</small></td>
              <td>{t.assignee ? <span className="named"><Avatar id={t.assigneeId!} name={t.assignee} />{t.assignee}</span> : 'Ninguém'}</td><td><Due t={t} /></td>
              <td>{t.priority === 'HIGH' || t.priority === 'URGENT' ? <Status tone="warn">{PRIORITY[t.priority]}</Status> : PRIORITY[t.priority]}</td>
              <td><Status tone={tone(t)}>{label(t)}</Status></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

export function Tasks() {
  const can = useCan()
  const users = useUsers()
  const [params, setParams] = useAddress()
  const [adding, setAdding] = useState(params.get('nova') === 'sim')
  const [board, setBoard] = useState(localStorage.getItem('nexus-tarefas') === 'quadro')
  const show = (value: boolean) => { setBoard(value); localStorage.setItem('nexus-tarefas', value ? 'quadro' : 'lista') }
  const navigate = useNavigate()
  const set = (name: string, value: string) => setParams((p) => { if (value) p.set(name, value); else p.delete(name); if (name !== 'page') p.delete('page'); return p }, { replace: true })
  const path = '/tasks?' + new URLSearchParams([...params].filter(([k]) => k !== 'nova'))
  const query = useQuery({ queryKey: [path], queryFn: () => api<{ items: TaskRow[]; total: number }>('GET', path), placeholderData: keepPreviousData })
  const page = Number(params.get('page') ?? 0)
  const selection = useSelection()
  const closed = params.get('state') === 'closed'
  return (
    <>
      <PageHead title="Tarefas"><Button kind="primary" onClick={() => setAdding(true)}>Nova tarefa</Button></PageHead>
      <div className="filters">
        <Select label="Mostrar" options={[['mine', 'Minhas tarefas'], ['all', can('TASKS_MANAGE') ? 'Todas' : 'Todas de que participo']]} value={params.get('scope') ?? 'mine'} onChange={(e) => set('scope', e.target.value)} />
        <Select label="Situação" options={[['open', 'Abertas'], ['closed', 'Encerradas'], ['any', 'Todas']]} value={params.get('state') ?? 'open'} onChange={(e) => set('state', e.target.value)} />
        {params.get('scope') === 'all' && <Select label="Responsável" empty="Qualquer pessoa" options={users.data?.map((u) => [u.id, u.name]) ?? []} value={params.get('assignee') ?? ''} onChange={(e) => set('assignee', e.target.value)} />}
        <label className="toggle"><input type="checkbox" checked={params.get('overdue') === 'true'} onChange={(e) => set('overdue', e.target.checked ? 'true' : '')} />Atrasadas</label>
        <label className="toggle"><input type="checkbox" checked={params.get('approval') === 'true'} onChange={(e) => set('approval', e.target.checked ? 'true' : '')} />Só aprovações</label>
        {params.get('from') && <Button onClick={() => setParams((p) => { ['from', 'to', 'page'].forEach((k) => p.delete(k)); return p })}>Prazo {params.get('from') === params.get('to') ? formatDate(params.get('from')!) : `de ${formatDate(params.get('from')!)}${params.get('to') ? ` a ${formatDate(params.get('to')!)}` : ''}`} ×</Button>}
      </div>
      <Loaded query={query}>
        {({ items, total }) => total === 0 ? <Empty title="Nenhuma tarefa aqui"><p>Crie uma tarefa ou inicie um processo.</p></Empty> : (
          <>
            <div className="count-line"><p className="count">{plural(total, 'tarefa', 'tarefas')}</p>
              <div className="views" role="group" aria-label="Como mostrar"><button type="button" aria-pressed={!board} onClick={() => show(false)}><List size={16} aria-hidden="true" />Lista</button><button type="button" aria-pressed={board} onClick={() => show(true)}><Kanban size={16} aria-hidden="true" />Quadro</button></div></div>
            {!board && <TaskBatch selection={selection} />}
            {board ? <TaskBoard items={items} path={path} whole={total <= 50} /> : <TaskTable items={items} selection={closed ? undefined : selection} />}
            {total > 50 && <nav className="pager" aria-label="Páginas"><Button disabled={page === 0} onClick={() => set('page', page > 1 ? String(page - 1) : '')}>Anterior</Button><span>Página {page + 1} de {Math.ceil(total / 50)}</span><Button disabled={(page + 1) * 50 >= total} onClick={() => set('page', String(page + 1))}>Próxima</Button></nav>}
          </>
        )}
      </Loaded>
      {adding && <TaskForm onClose={() => { setAdding(false); set('nova', '') }} onSaved={(id) => navigate('/tarefas/' + id)} />}
    </>
  )
}

/** Concluir, decidir ou passar adiante várias tarefas. Cada uma segue as regras de quando é aberta sozinha. */
function TaskBatch({ selection }: { selection: Selection }) {
  const can = useCan()
  const users = useUsers()
  const bulk = useBulk()
  const [passing, setPassing] = useState<string>()
  const run = (each: (id: string) => Promise<unknown>) => bulk.run(selection.list, async (t) => { await each(t.id); selection.toggle([t], false) }).then(() => setPassing(undefined))
  const names = selection.list.slice(0, 12).map((t) => '• ' + t.name).join('\n') + (selection.size > 12 ? `\ne mais ${selection.size - 12}` : '')
  const pass = async (id: string) => {
    const { task: t, ...d } = await api<Detail>('GET', '/tasks/' + id)
    await api('PUT', '/tasks/' + id, { title: t.title, description: d.description, priority: t.priority, dueOn: t.dueOn, recurrence: d.recurrence, assigneeId: passing, participants: d.participants, items: d.items, employeeId: t.employeeId, approval: t.approval })
  }
  return (
    <>
      <SelectionBar selection={selection} label={['tarefa selecionada', 'tarefas selecionadas']}>
        <Button busy={bulk.busy} onClick={() => confirm(`Concluir ${plural(selection.size, 'tarefa', 'tarefas')}?\n\n${names}`) && run((id) => api('POST', `/tasks/${id}/status`, { status: 'DONE' }))}>Concluir</Button>
        {can('APPROVALS_DECIDE') && <Button busy={bulk.busy} onClick={() => confirm(`Aprovar ${plural(selection.size, 'pedido', 'pedidos')}? A decisão não pode ser desfeita.\n\n${names}`) && run((id) => api('POST', `/tasks/${id}/decision`, { approved: true, comment: '' }))}>Aprovar</Button>}
        {passing === undefined ? <Button disabled={bulk.busy} onClick={() => setPassing('')}>Passar para outra pessoa</Button>
          : <><select aria-label="Novo responsável" value={passing} onChange={(e) => setPassing(e.target.value)}><option value="">Escolha…</option>{users.data?.map((u) => <option key={u.id} value={u.id}>{u.name}</option>)}</select><Button disabled={!passing} busy={bulk.busy} onClick={() => run(pass)}>Passar</Button></>}
      </SelectionBar>
      <BulkStatus bulk={bulk} />
    </>
  )
}

interface FormValues { title: string; description: string; priority: string; dueOn: string; recurrence: string; assigneeId: string; items: string }

export function TaskForm({ detail, employee, onClose, onSaved }: { detail?: Detail; employee?: { id: string; name: string }; onClose: () => void; onSaved: (id: string) => void }) {
  const users = useUsers()
  const [draft, setDraft, forget] = useDraft('tarefa-nova', { title: '', description: '', items: '' })
  const [participants, setParticipants] = useState(detail?.participants ?? [])
  const form = useForm<FormValues>({ defaultValues: { title: detail?.task.title ?? draft.title, description: detail?.description ?? draft.description, priority: detail?.task.priority ?? 'NORMAL', dueOn: detail?.task.dueOn ?? '', recurrence: detail?.recurrence ?? 'NONE', items: detail?.items.map((i) => i.text).join('\n') ?? draft.items }, values: undefined })
  const keep = () => { if (!detail) { const { title, description, items } = form.getValues(); setDraft({ title, description, items }) } }
  const save = useSave(async ({ items, dueOn, assigneeId, ...v }: FormValues) => {
    const done = new Set(detail?.items.filter((i) => i.done).map((i) => i.text))
    const body = {
      ...v, dueOn: dueOn || null, assigneeId: assigneeId || null, participants, employeeId: detail ? detail.task.employeeId : employee?.id ?? null, approval: detail?.task.approval ?? false,
      items: items.split('\n').map((t) => t.trim()).filter(Boolean).map((text) => ({ text, done: done.has(text) })),
    }
    return detail ? (await api('PUT', '/tasks/' + detail.task.id, body), detail.task.id) : (await api<{ id: string }>('POST', '/tasks', body)).id
  }, detail ? 'Tarefa atualizada.' : 'Tarefa criada.', (id) => { if (!detail) forget(); onSaved(id) })
  return (
    <Dialog title={detail ? 'Editar tarefa' : 'Nova tarefa'} onClose={onClose}>
      <Loaded query={users}>
        {(list) => (
          <form onBlur={keep} onSubmit={form.handleSubmit((v) => save.mutate(v))}>
            {employee && <p className="note">Sobre {employee.name}</p>}
            <Input label="Título" required maxLength={200} autoFocus {...form.register('title')} />
            <Field label="Descrição">{(ids) => <textarea rows={3} maxLength={5000} {...ids} {...form.register('description')} />}</Field>
            <div className="grid">
              <Select label="Responsável" empty="Ninguém ainda" options={list.filter((u) => !detail?.task.approval || u.decides).map((u) => [u.id, u.name])} defaultValue={detail?.task.assigneeId ?? ''} {...form.register('assigneeId', { value: detail?.task.assigneeId ?? '' })} />
              <Select label="Prioridade" options={Object.entries(PRIORITY)} {...form.register('priority')} />
              <Input label="Prazo" type="date" {...form.register('dueOn')} />
              {!detail?.task.processId && <Select label="Repetição" options={Object.entries(RECURRENCE)} {...form.register('recurrence')} />}
            </div>
            <Field label="Subtarefas" hint="Uma por linha.">{(ids) => <textarea rows={3} {...ids} {...form.register('items')} />}</Field>
            {list.length > 1 && <details className="absent"><summary>Participantes{participants.length > 0 && ` (${participants.length})`}</summary><CheckList legend="Também acompanham e comentam" options={list.map((u) => [u.id, u.name])} value={participants} onChange={setParticipants} /></details>}
            <ErrorNote error={save.error} />
            <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>{detail ? 'Salvar' : 'Criar tarefa'}</Button><Button onClick={onClose}>Cancelar</Button></div>
          </form>
        )}
      </Loaded>
    </Dialog>
  )
}

export function TaskPage() {
  const { id } = useParams()
  return <Loaded query={useApi<Detail>('/tasks/' + id)}>{(d) => <TaskView key={d.task.id} d={d} />}</Loaded>
}

function TaskView({ d }: { d: Detail }) {
  const { task: t } = d
  const users = useUsers()
  const [editing, setEditing] = useState(false)
  const [comment, setComment, forget] = useDraft('tarefa:' + t.id, '')
  const [stopping, setStopping] = useState(false)
  const [state, setState] = useState<string>()
  const [marks, setMarks] = useState<Record<number, boolean>>({})
  const unmark = (index: number) => setMarks(({ [index]: _, ...rest }) => rest)
  const status = useSave((v: { status: string; stop?: boolean }) => api('POST', `/tasks/${t.id}/status`, v), 'Situação atualizada.', () => { setStopping(false); setState(undefined) })
  const items = useSave(async ({ index, item }: { index: number; item: Item }) => {
    try { await api('POST', `/tasks/${t.id}/items/${index}`, item) } catch (e) { unmark(index); throw e }
    return index
  }, undefined, unmark)
  const decide = useSave((approved: boolean) => api('POST', `/tasks/${t.id}/decision`, { approved, comment }), undefined, forget)
  const send = useSave(() => api('POST', `/tasks/${t.id}/comments`, { body: comment }), undefined, forget)
  const open = t.status !== 'DONE' && t.status !== 'CANCELLED'
  const ask = (approved: boolean) => {
    const pending = d.process?.openBefore ?? []
    if (!approved && !comment.trim()) return decide.mutate(false) // o servidor explica que falta o motivo
    if (confirm([approved ? `Aprovar “${t.title}”?` : `Recusar “${t.title}”? O processo será encerrado.`, approved && pending.length > 0 && `Ainda em aberto: ${pending.join(', ')}.`, 'A decisão não pode ser desfeita.'].filter(Boolean).join('\n\n'))) decide.mutate(approved)
  }
  return (
    <>
      <Link className="back" to={t.processId ? '/processos/' + t.processId : '/tarefas'}>← {t.process ?? 'Tarefas'}</Link>
      <PageHead title={t.title} lead={<><Status tone={tone(t)}>{label(t)}</Status> {t.approval && 'Aprovação'}</>}>{d.canEdit && <Button onClick={() => setEditing(true)}>Editar</Button>}</PageHead>
      {t.blocked && open && <p className="note">Esta etapa espera uma aprovação anterior no processo.</p>}
      {d.covering && <p className="note">Você decide no lugar de {t.assignee}.</p>}
      {d.canDecide && d.ownRequest && <p className="note note-warn">O pedido é seu ou veio de uma automação sua, então outra pessoa precisa aprovar. Passe esta aprovação para alguém em Editar.</p>}
      {d.canDecide && d.process && d.process.openBefore.length > 0 && <p className="note note-warn">Etapas anteriores ainda em aberto: {d.process.openBefore.join(', ')}.</p>}
      <div className="split">
        <div>
          {d.process && (Object.keys(d.process.fields).length > 0 || d.process.hidden > 0) && (
            <section className="panel">
              <h2>{d.process.template ?? t.process}</h2>
              <Fields values={d.process.fields} hidden={d.process.hidden} />
            </section>
          )}
          {(d.description || d.items.length > 0) && (
            <section className="panel">
              {d.description && <p className="prose">{d.description}</p>}
              {d.items.length > 0 && <><h2>Subtarefas</h2><ul>{d.items.map((i, n) => <li key={n}><label className="toggle"><input type="checkbox" checked={marks[n] ?? i.done} disabled={!d.canWork || !open} onChange={(e) => { setMarks({ ...marks, [n]: e.target.checked }); items.mutate({ index: n, item: { text: i.text, done: e.target.checked } }) }} />{i.text}</label></li>)}</ul></>}
              <ErrorNote error={items.error} />
            </section>
          )}
          <section className="panel">
            <h2>Andamento</h2>
            <ul className="history">
              {d.events.map((e, i) => (
                <li key={i}>
                  <p><b>{e.actor}</b> {e.kind === 'COMMENT' ? 'comentou' : e.kind === 'STATUS' ? `mudou para ${e.body}` : e.kind === 'ASSIGNED' ? `passou para ${e.body}` : e.kind === 'DUE' ? (e.body ? `mudou o prazo para ${formatDate(e.body)}${e.actor === 'Sistema' ? ', porque a data no cadastro mudou' : ''}` : 'retirou o prazo') : EVENT[e.kind]}</p>
                  {(e.kind === 'COMMENT' || e.kind === 'REJECTED' || e.kind === 'APPROVED') && e.body && <p className="prose">{e.body}</p>}
                  <small title={formatDateTime(e.createdAt)}>{ago(e.createdAt)}</small>
                </li>
              ))}
            </ul>
            <Field label={d.canDecide ? 'Comentário da decisão' : 'Comentário'} hint={d.canDecide ? 'Obrigatório para recusar.' : undefined}>{(ids) => <textarea rows={3} maxLength={2000} value={comment} onChange={(e) => setComment(e.target.value)} {...ids} />}</Field>
            <ErrorNote error={decide.error ?? send.error} />
            <div className="form-actions">
              {d.canDecide && <>{!d.ownRequest && <Button kind="primary" busy={decide.isPending} onClick={() => ask(true)}>Aprovar</Button>}<Button kind="danger" busy={decide.isPending} onClick={() => ask(false)}>Recusar</Button></>}
              <Button disabled={!comment.trim()} busy={send.isPending} onClick={() => send.mutate(undefined)}>Comentar</Button>
            </div>
          </section>
        </div>
        <section className="panel">
          {d.canWork && <form className="setting" onSubmit={(e) => { e.preventDefault(); if (state === 'CANCELLED' && d.recurrence !== 'NONE') setStopping(true); else if (state) status.mutate({ status: state }) }}><Select label="Situação" value={state ?? t.status} options={Object.entries(STATE).filter(([s]) => !(t.approval && (s === 'DONE' || (s === 'CANCELLED' && t.processId))))} onChange={(e) => setState(e.target.value)} />{state && state !== t.status && <div className="actions"><Button type="submit" kind="primary" busy={status.isPending}>Mudar para {STATE[state]!.toLowerCase()}</Button><Button kind="quiet" onClick={() => setState(undefined)}>Desfazer</Button></div>}</form>}
          <ErrorNote error={status.error} />
          <dl className="sheet">
            <dt>Responsável</dt><dd>{t.assignee ?? 'Ninguém'}</dd><dt>Prazo</dt><dd><Due t={t} /></dd><dt>Prioridade</dt><dd>{PRIORITY[t.priority]}</dd>
            {d.recurrence !== 'NONE' && <><dt>Repetição</dt><dd>{RECURRENCE[d.recurrence]}</dd></>}
            {t.employeeId && <><dt>Colaborador</dt><dd><Link to={'/pessoas/' + t.employeeId}>{t.employee}</Link></dd></>}
            {d.process?.starter && <><dt>Pedido por</dt><dd>{d.process.starter}</dd></>}
            {d.participants.length > 0 && <><dt>Participantes</dt><dd>{d.participants.map((p) => users.data?.find((u) => u.id === p)?.name).filter(Boolean).join(', ')}</dd></>}
            <dt>Criada por</dt><dd>{d.creator}, {ago(d.createdAt)}</dd>
          </dl>
        </section>
      </div>
      {stopping && (
        <Dialog title="Cancelar tarefa que se repete" onClose={() => setStopping(false)}>
          <p>Cancelando só esta vez, a próxima é criada normalmente.</p>
          <ErrorNote error={status.error} />
          <div className="form-actions"><Button kind="primary" busy={status.isPending} onClick={() => status.mutate({ status: 'CANCELLED' })}>Só esta vez</Button>
            <Button kind="danger" busy={status.isPending} onClick={() => status.mutate({ status: 'CANCELLED', stop: true })}>Encerrar a repetição</Button></div>
        </Dialog>
      )}
      {editing && <TaskForm detail={d} onClose={() => setEditing(false)} onSaved={() => setEditing(false)} />}
    </>
  )
}

const Fields = ({ values, hidden }: { values: Record<string, string>; hidden: number }) => (
  <>
    <dl className="sheet">{Object.entries(values).map(([k, v]) => <div key={k}><dt>{k}</dt><dd className="prose">{v}</dd></div>)}</dl>
    {hidden > 0 && <p className="muted">{hidden === 1 ? 'Um campo só aparece' : `${hidden} campos só aparecem`} para quem pediu, aprova ou gerencia o processo.</p>}
  </>
)

export function Calendar() {
  const can = useCan()
  const [params, setParams] = useAddress()
  const month = params.get('mes') ?? today().slice(0, 7), all = params.get('scope') === 'all'
  const [y, m] = month.split('-').map(Number) as [number, number]
  const days = new Date(y, m, 0).getDate(), blank = new Date(y, m - 1, 1).getDay()
  const key = (d: number) => `${month}-${String(d).padStart(2, '0')}`
  const go = (delta: number) => { const d = new Date(y, m - 1 + delta, 1); setParams((p) => { p.set('mes', `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`); return p }) }
  const query = useApi<{ items: TaskRow[] }>(`/tasks?state=any&scope=${all ? 'all' : 'mine'}&from=${key(1)}&to=${key(days)}`)
  return (
    <>
      <PageHead title={new Date(y, m - 1, 1).toLocaleDateString('pt-BR', { month: 'long', year: 'numeric' }).replace(/^./, (c) => c.toUpperCase())}>
        <Button aria-label="Mês anterior" onClick={() => go(-1)}>←</Button><Button aria-label="Próximo mês" onClick={() => go(1)}>→</Button>
        <label className="toggle"><input type="checkbox" checked={all} onChange={(e) => setParams((p) => { if (e.target.checked) p.set('scope', 'all'); else p.delete('scope'); return p })} />{can('TASKS_MANAGE') ? 'De todas as pessoas' : 'Todas de que participo'}</label>
      </PageHead>
      <Loaded query={query}>
        {({ items }) => (
          <ol className="calendar">
            {['Dom', 'Seg', 'Ter', 'Qua', 'Qui', 'Sex', 'Sáb'].map((d) => <li key={d} className="weekday" aria-hidden="true">{d}</li>)}
            {Array.from({ length: days }, (_, i) => i + 1).map((d) => {
              const list = items.filter((t) => t.dueOn === key(d) && t.status !== 'CANCELLED')
              return (
                <li key={d} style={d === 1 ? { gridColumnStart: blank + 1 } : undefined} className={(key(d) === today() ? 'today' : '') + (list.length ? '' : ' free')}>
                  <time dateTime={key(d)}>{d}</time>
                  {list.slice(0, 4).map((t) => <Link key={t.id} to={'/tarefas/' + t.id} className={t.status === 'DONE' ? 'done' : t.overdue ? 'late' : ''} title={`${t.title}${t.assignee ? ', ' + t.assignee : ''}`}>{t.title}</Link>)}
                  {list.length > 4 && <Link className="more-link" to={`/tarefas?state=any&scope=${all ? 'all' : 'mine'}&from=${key(d)}&to=${key(d)}`}>Mais {list.length - 4}</Link>}
                </li>
              )
            })}
          </ol>
        )}
      </Loaded>
    </>
  )
}

export function ProcessList({ items }: { items: ProcessRow[] }) {
  return (
    <div className="table-wrap">
      <table>
        <thead><tr><th>Processo</th><th>Colaborador</th><th>Andamento</th><th>Próximo prazo</th><th>Situação</th></tr></thead>
        <tbody>
          {items.map((p) => (
            <tr key={p.id}>
              <td><Link to={'/processos/' + p.id}><b>{p.name}</b></Link><small>Iniciado {ago(p.startedAt)}{p.starter && ` por ${p.starter}`}</small></td>
              <td>{p.employeeId ? <Link to={'/pessoas/' + p.employeeId}>{p.employee}</Link> : '—'}</td>
              <td><Progress p={p} /></td><td>{p.nextDue ? <span className={p.overdue ? 'late' : ''}>{formatDate(p.nextDue)}{p.overdue && ' · atrasado'}</span> : '—'}</td>
              <td><Status tone={p.status === 'DONE' ? 'ok' : p.status === 'OPEN' ? (p.overdue ? 'warn' : 'ok') : 'off'}>{PROCESS[p.status]}</Status></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

const Progress = ({ p }: { p: ProcessRow }) => <span className="progress"><progress max={p.steps} value={p.done} aria-label="Etapas encerradas" />{p.done} de {p.steps}</span>

export function Processes() {
  const can = useCan()
  const navigate = useNavigate()
  const [closed, setClosed] = useState(false)
  const [starting, setStarting] = useState(false)
  return (
    <>
      <PageHead title="Processos">{can('TASKS_MANAGE') && <Button kind="primary" onClick={() => setStarting(true)}>Iniciar processo</Button>}</PageHead>
      <div className="filters"><Select label="Situação" value={closed ? '1' : ''} options={[['', 'Em andamento'], ['1', 'Encerrados']]} onChange={(e) => setClosed(!!e.target.value)} /></div>
      <Loaded query={useApi<ProcessRow[]>('/processes?closed=' + closed)}>
        {(list) => list.length === 0 ? <Empty title={closed ? 'Nenhum processo encerrado' : can('TASKS_MANAGE') ? 'Nenhum processo em andamento' : 'Nenhum processo em andamento com você'}><p>{can('TASKS_MANAGE') ? 'Admissão, desligamento, férias e fechamentos já têm modelos prontos.' : 'Aqui aparecem os que você pediu ou em que tem alguma etapa. Quem gerencia as tarefas vê todos.'}</p></Empty> : <ProcessList items={list} />}
      </Loaded>
      {starting && <StartProcess onClose={() => setStarting(false)} onStarted={(id) => navigate('/processos/' + id)} />}
    </>
  )
}

interface StartValues { templateId: string; name: string; assigneeId: string; startOn: string; fields: Record<string, string> }
/** @param again um processo encerrado que será refeito, com o que já tinha sido informado */
export function StartProcess({ employee, again, onClose, onStarted }: { employee?: { id: string; name: string }; again?: { templateId: string; fields: Record<string, string> }; onClose: () => void; onStarted: (id: string) => void }) {
  const can = useCan()
  const templates = useApi<Template[]>('/process-templates')
  return (
    <Dialog title={again ? 'Refazer processo' : 'Iniciar processo'} onClose={onClose}>
      <Loaded query={templates}>{(list) => <StartForm {...{ list, employee, again, onClose, onStarted }} picks={can('PEOPLE_VIEW')} />}</Loaded>
    </Dialog>
  )
}

function StartForm({ list, employee, again, picks, onClose, onStarted }: { list: Template[]; employee?: { id: string; name: string }; again?: { templateId: string; fields: Record<string, string> }; picks: boolean; onClose: () => void; onStarted: (id: string) => void }) {
  const users = useUsers()
  const [person, setPerson] = useState(employee)
  const [v, setV] = useState<StartValues>({ templateId: again?.templateId ?? '', name: '', assigneeId: '', startOn: today(), fields: again?.fields ?? {} })
  const template = list.find((t) => t.id === v.templateId && t.active)
  // O nome do colaborador não entra no nome do processo: quem não pode vê-lo em Pessoas também lê os nomes dos processos.
  const start = useSave((repeat: boolean) => api<{ id: string }>('POST', '/processes', { ...v, assigneeId: v.assigneeId || null, employeeId: person?.id ?? null, repeat }), 'Processo iniciado.', ({ id }) => onStarted(id))
  return (
    <form onSubmit={(e) => { e.preventDefault(); start.mutate(false) }}>
      <Select label="Modelo" required empty="Escolha…" options={list.filter((t) => t.active).map((t) => [t.id, t.name])} value={template ? v.templateId : ''} onChange={(e) => setV({ ...v, templateId: e.target.value })} />
      {(picks || person) && <PersonPicker hint="Opcional. Dá para ligar depois, quando a pessoa ainda não está no cadastro." value={person} onChange={setPerson} />}
      {template && <FieldInputs fields={template.fields} values={v.fields} onChange={(fields) => setV({ ...v, fields })} />}
      <div className="grid">
        <Input label="Início" type="date" required value={v.startOn} onChange={(e) => setV({ ...v, startOn: e.target.value })} />
        <Select label="Responsável padrão" empty="Eu" options={users.data?.map((u) => [u.id, u.name]) ?? []} hint="Para as etapas sem responsável no modelo." value={v.assigneeId} onChange={(e) => setV({ ...v, assigneeId: e.target.value })} />
      </div>
      <Input label="Nome do processo" maxLength={200} placeholder={template?.name} hint="Opcional. Não escreva o nome do colaborador: ele já aparece para quem pode vê-lo." value={v.name} onChange={(e) => setV({ ...v, name: e.target.value })} />
      {template && <p className="muted">{plural(template.steps.length, 'etapa', 'etapas')}: {template.steps.map((s) => s.title).join(', ')}.</p>}
      <ErrorNote error={start.error} />
      <div className="form-actions"><Button type="submit" kind="primary" busy={start.isPending}>Iniciar</Button>
        {start.error instanceof ApiError && start.error.status === 409 && <Button onClick={() => start.mutate(true)}>Iniciar outro mesmo assim</Button>}
        <Button onClick={onClose}>Cancelar</Button></div>
    </form>
  )
}

export function FieldInputs({ fields, values, onChange }: { fields: CustomField[]; values: Record<string, string>; onChange: (v: Record<string, string>) => void }) {
  return <>{fields.map((f) => <Input key={f.label} label={f.label} required={f.required} maxLength={1000} hint={f.restricted ? 'Só quem aprova ou gerencia o processo vê este campo.' : undefined} value={values[f.label] ?? ''} onChange={(e) => onChange({ ...values, [f.label]: e.target.value })} />)}</>
}

/** Pedidos ao RH: qualquer pessoa com acesso a tarefas pede e acompanha. */
export function Requests() {
  const [asking, setAsking] = useState<Requestable | null>(null)
  const open = useApi<ProcessRow[]>('/processes?mine=true'), closed = useApi<ProcessRow[]>('/processes?mine=true&closed=true')
  return (
    <>
      <PageHead title="Pedidos ao RH" lead="Escolha o assunto, preencha e acompanhe por aqui." />
      <Loaded query={useApi<Requestable[]>('/requests')}>
        {(list) => list.length === 0 ? <Empty title="Nenhum assunto aceita pedidos ainda"><p>Quem gerencia os processos define, em Modelos de processo, quais aceitam pedidos.</p></Empty> : (
          <div className="roles">{list.map((t) => <article key={t.id} className="panel"><header><h2>{t.name}</h2></header><p className="muted">{t.description}</p><div><Button kind="primary" aria-label={`Pedir: ${t.name}`} onClick={() => setAsking(t)}>Pedir</Button></div></article>)}</div>
        )}
      </Loaded>
      <section><h2>O que eu iniciei</h2>
        <Loaded query={open}>{(a) => <Loaded query={closed}>{(b) => a.length + b.length === 0 ? <p className="calm">Nada ainda.</p> : <ProcessList items={[...a, ...b]} />}</Loaded>}</Loaded>
      </section>
      {asking && <RequestForm template={asking} onClose={() => setAsking(null)} />}
    </>
  )
}
interface Requestable { id: string; name: string; description: string; fields: CustomField[] }

function RequestForm({ template, onClose }: { template: Requestable; onClose: () => void }) {
  const can = useCan()
  const [person, setPerson] = useState<{ id: string; name: string }>()
  // Campo restrito não vira rascunho: o que fica no navegador não é cifrado.
  const [draft, setDraft, forget] = useDraft<Record<string, string>>('pedido:' + template.id, {})
  const [secret, setSecret] = useState<Record<string, string>>({})
  const hidden = new Set(template.fields.filter((f) => f.restricted).map((f) => f.label)), fields = { ...draft, ...secret }
  const split = (v: Record<string, string>, inside: boolean) => Object.fromEntries(Object.entries(v).filter(([k]) => hidden.has(k) === inside))
  const setFields = (v: Record<string, string>) => { setDraft(split(v, false)); setSecret(split(v, true)) }
  const send = useSave((repeat: boolean) => api('POST', '/requests', { templateId: template.id, employeeId: person?.id ?? null, fields, repeat }), 'Pedido enviado.', () => { forget(); onClose() })
  return (
    <Dialog title={template.name} onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); send.mutate(false) }}>
        {can('PEOPLE_VIEW') && <PersonPicker label="Sobre qual colaborador" hint="Deixe vazio se não for sobre alguém." value={person} onChange={setPerson} />}
        <FieldInputs fields={template.fields} values={fields} onChange={setFields} />
        <ErrorNote error={send.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={send.isPending}>Enviar pedido</Button>{send.error instanceof ApiError && send.error.status === 409 && <Button onClick={() => send.mutate(true)}>Enviar outro mesmo assim</Button>}<Button onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

interface Substitution { userId: string; name: string; substituteId: string; substitute: string; startsOn: string; endsOn: string; active: boolean }

/** Quem decide as aprovações de uma pessoa enquanto ela estiver fora. */
export function SubstituteOf({ user }: { user: string }) {
  const me = useSession().data?.user?.id
  const query = useApi<Substitution[]>('/substitutes'), people = useUsers()
  const empty = { substituteId: '', startsOn: today(), endsOn: '' }
  const [form, setForm] = useState<typeof empty>()
  const save = useSave((v: typeof empty) => api('PUT', '/substitutes/' + user, v), 'Substituto indicado. Os dois foram avisados.', () => setForm(undefined))
  const remove = useSave(() => api('DELETE', '/substitutes/' + user), 'Substituição encerrada.')
  return (
    <Loaded query={query}>
      {(all) => {
        const current = all.find((s) => s.userId === user), covering = user === me ? all.filter((s) => s.substituteId === me) : []
        return (
          <>
            {current ? <p><b>{current.substitute}</b> decide {current.startsOn === current.endsOn ? `em ${formatDate(current.startsOn)}` : `de ${formatDate(current.startsOn)} a ${formatDate(current.endsOn)}`}.</p>
              : <p>Vai se ausentar? Escolha quem decide as aprovações enquanto isso. Ninguém aprova o próprio pedido, nem como substituto.</p>}
            {covering.map((s) => <p key={s.userId}>Você decide no lugar de <b>{s.name}</b> de {formatDate(s.startsOn)} a {formatDate(s.endsOn)}.</p>)}
            {!form && <div className="actions"><Button onClick={() => setForm(current ? { substituteId: current.substituteId, startsOn: current.startsOn, endsOn: current.endsOn } : empty)}>{current ? 'Alterar' : 'Indicar substituto'}</Button>
              {current && <Button kind="quiet" busy={remove.isPending} onClick={() => remove.mutate(undefined)}>Encerrar</Button>}</div>}
            {form && (
              <form onSubmit={(e) => { e.preventDefault(); save.mutate(form) }}>
                <Select label="Quem substitui" required empty="Escolha…" options={people.data?.filter((p) => p.decides && p.id !== user).map((p) => [p.id, p.name]) ?? []} value={form.substituteId} onChange={(e) => setForm({ ...form, substituteId: e.target.value })} />
                <Input label="De" type="date" required value={form.startsOn} onChange={(e) => setForm({ ...form, startsOn: e.target.value })} />
                <Input label="Até" type="date" required min={form.startsOn} value={form.endsOn} onChange={(e) => setForm({ ...form, endsOn: e.target.value })} />
                <ErrorNote error={save.error} />
                <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={() => setForm(undefined)}>Cancelar</Button></div>
              </form>
            )}
            <ErrorNote error={remove.error} />
          </>
        )
      }}
    </Loaded>
  )
}

/** Quem gerencia as tarefas indica o substituto de quem faltou sem avisar. */
function Substitutions() {
  const people = useUsers(), all = useApi<Substitution[]>('/substitutes')
  const [user, setUser] = useState('')
  return (
    <section className="panel narrow setting">
      <h2>Substitutos para aprovações</h2>
      {all.data?.map((s) => <p key={s.userId}><b>{s.substitute}</b> no lugar de <b>{s.name}</b>, de {formatDate(s.startsOn)} a {formatDate(s.endsOn)}{!s.active && ' (ainda não começou)'}</p>)}
      <Select label="Quem está fora" empty="Escolha…" options={people.data?.filter((p) => p.decides).map((p) => [p.id, p.name]) ?? []} value={user} onChange={(e) => setUser(e.target.value)} />
      {user && <SubstituteOf key={user} user={user} />}
    </section>
  )
}

export function Workload() {
  return (
    <>
      <PageHead title="Carga da equipe" lead="Tarefas em aberto de cada pessoa." />
      <Loaded query={useApi<{ id: string; name: string; open: number; overdue: number; week: number }[]>('/tasks/workload')}>
        {(list) => list.length === 0 ? <Empty title="Ninguém tem tarefas em aberto" /> : (
          <div className="table-wrap narrow"><table>
            <thead><tr><th>Pessoa</th><th>Em aberto</th><th>Atrasadas</th><th>Vencem em 7 dias</th></tr></thead>
            <tbody>{list.map((p) => <tr key={p.id}><td><Link to={'/tarefas?scope=all&assignee=' + p.id}><b>{p.name}</b></Link></td><td>{p.open}</td><td>{p.overdue > 0 ? <Link className="late" to={`/tarefas?scope=all&overdue=true&assignee=${p.id}`}>{p.overdue}</Link> : 0}</td><td>{p.week}</td></tr>)}</tbody>
          </table></div>
        )}
      </Loaded>
      <Substitutions />
    </>
  )
}

export function ProcessPage() {
  const { id } = useParams()
  const can = useCan()
  const navigate = useNavigate()
  const [again, setAgain] = useState(false)
  const [linking, setLinking] = useState(false)
  const [person, setPerson] = useState<{ id: string; name: string }>()
  const cancel = useSave(() => api('POST', `/processes/${id}/cancel`), 'Processo cancelado.')
  const withdraw = useSave(() => api('POST', `/requests/${id}/withdraw`), 'Pedido cancelado.')
  const link = useSave(() => api('PUT', `/processes/${id}/employee`, { employeeId: person!.id }), 'Processo ligado ao colaborador.', () => setLinking(false))
  return (
    <Loaded query={useApi<{ process: ProcessRow; fields: Record<string, string>; hidden: number; steps: TaskRow[]; missingDocuments: { categoryId: string; name: string }[]; decisions: Said[]; comments: Said[]; canWithdraw: boolean }>('/processes/' + id)}>
      {({ process: p, fields, hidden, steps, missingDocuments, decisions, comments, canWithdraw }) => (
        <>
          <Link className="back" to="/processos">← Processos</Link>
          <PageHead title={p.name} lead={<><Status tone={p.status === 'OPEN' || p.status === 'DONE' ? 'ok' : 'off'}>{PROCESS[p.status]}</Status> <Progress p={p} /></>}>
            {can('TASKS_MANAGE') && !p.employeeId && can('PEOPLE_VIEW') && <Button onClick={() => setLinking(true)}>Ligar a um colaborador</Button>}
            {can('TASKS_MANAGE') && p.templateId && (p.status === 'REJECTED' || p.status === 'CANCELLED') && <Button onClick={() => setAgain(true)}>Refazer</Button>}
            {can('TASKS_MANAGE') && p.status === 'OPEN' && <Button kind="danger" busy={cancel.isPending} onClick={() => confirm('Cancelar o processo e as etapas em aberto?') && cancel.mutate(undefined)}>Cancelar processo</Button>}
            {!can('TASKS_MANAGE') && canWithdraw && <Button kind="danger" busy={withdraw.isPending} onClick={() => confirm('Desistir deste pedido?') && withdraw.mutate(undefined)}>Desistir do pedido</Button>}
          </PageHead>
          <ErrorNote error={cancel.error ?? withdraw.error} />
          {p.status === 'REJECTED' && p.employeeId && can('PEOPLE_EDIT') && /admiss/i.test(p.template ?? p.name) && <p className="note">Se a pessoa já está no cadastro e não virá mais, informe a situação <Link to={'/pessoas/' + p.employeeId}>Não admitido</Link>. Ela sai das contagens.</p>}
          <dl className="sheet wide">
            {p.employeeId && <><dt>Colaborador</dt><dd><Link to={'/pessoas/' + p.employeeId}>{p.employee}</Link></dd></>}
            <dt>Iniciado</dt><dd>{formatDateTime(p.startedAt)}{p.starter && ` por ${p.starter}`}</dd>{p.finishedAt && <><dt>Encerrado</dt><dd>{formatDateTime(p.finishedAt)}</dd></>}
            {Object.entries(fields).map(([k, v]) => <div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}
          </dl>
          {hidden > 0 && <Fields values={{}} hidden={hidden} />}
          {decisions.map((d, i) => <p key={i} className={d.kind === 'REJECTED' ? 'note note-warn' : 'note'}><b>{d.actor}</b> {d.kind === 'REJECTED' ? 'recusou' : 'aprovou'} {ago(d.createdAt)}. {d.body}</p>)}
          <section>
            <h2>Etapas</h2>
            <ol className="steps">
              {steps.map((t) => (
                <li key={t.id} className={t.status === 'DONE' && t.decision !== 'REJECTED' ? 'done' : ''}>{(() => {
                  const content = <><b>{t.title}</b> <Status tone={tone(t)}>{label(t)}</Status><span>{t.assignee ?? 'Ninguém'} · <Due t={t} />{t.approval && ' · aprovação'}</span></>
                  return t.canOpen ? <Link to={'/tarefas/' + t.id}>{content}</Link> : <div>{content}</div>
                })()}</li>
              ))}
            </ol>
          </section>
          {p.status === 'OPEN' && missingDocuments.length > 0 && <p className="note note-warn">Para concluir, falta anexar: {missingDocuments.map((m) => m.name).join(', ')}.</p>}
          <Talk id={p.id} comments={comments} />
          <DocumentsPanel owner={{ processId: p.id }} canAdd={p.status === 'OPEN' || can('DOCUMENTS_MANAGE')} />
          {again && <StartProcess employee={p.employeeId ? { id: p.employeeId, name: p.employee! } : undefined} again={{ templateId: p.templateId!, fields }} onClose={() => setAgain(false)} onStarted={(next) => { setAgain(false); navigate('/processos/' + next) }} />}
          {linking && (
            <Dialog title="Ligar a um colaborador" onClose={() => setLinking(false)}>
              <form onSubmit={(e) => { e.preventDefault(); link.mutate(undefined) }}>
                <PersonPicker value={person} onChange={setPerson} />
                <ErrorNote error={link.error} />
                <div className="form-actions"><Button type="submit" kind="primary" disabled={!person} busy={link.isPending}>Ligar</Button><Button onClick={() => setLinking(false)}>Cancelar</Button></div>
              </form>
            </Dialog>
          )}
        </>
      )}
    </Loaded>
  )
}

/** Conversa entre quem pediu e quem cuida das etapas. */
function Talk({ id, comments }: { id: string; comments: Said[] }) {
  const [body, setBody, forget] = useDraft('processo:' + id, '')
  const send = useSave((text: string) => api('POST', `/processes/${id}/comments`, { body: text }), 'Mensagem enviada.', forget)
  return (
    <section className="panel">
      <h2>Conversa</h2>
      <ul className="history">{comments.map((c, i) => <li key={i}><p><b>{c.actor}</b></p><p className="prose">{c.body}</p><small title={formatDateTime(c.createdAt)}>{ago(c.createdAt)}</small></li>)}</ul>
      <form onSubmit={(e) => { e.preventDefault(); if (body.trim()) send.mutate(body) }}>
        <Field label="Mensagem" hint="Quem pediu e os responsáveis pelas etapas recebem um aviso.">{(ids) => <textarea rows={2} required maxLength={5000} value={body} onChange={(e) => setBody(e.target.value)} {...ids} />}</Field>
        <ErrorNote error={send.error} />
        <div className="form-actions"><Button type="submit" busy={send.isPending}>Enviar</Button></div>
      </form>
    </section>
  )
}

export function Templates() {
  const [editing, setEditing] = useState<Template | 'new' | null>(null)
  return (
    <>
      <PageHead title="Modelos de processo" lead="Mudanças valem para os próximos processos. Os que já começaram não mudam."><Button kind="primary" onClick={() => setEditing('new')}>Novo modelo</Button></PageHead>
      <Loaded query={useApi<Template[]>('/process-templates')}>
        {(list) => (
          <div className="roles">
            {list.map((t) => (
              <article key={t.id} className="panel">
                <header><h2>{t.name}</h2>{!t.active ? <Status tone="off">Inativo</Status> : t.requestAssigneeId && <Status tone="ok">Aceita pedidos</Status>}</header>
                <p className="muted">{t.description}</p>
                <details><summary>{plural(t.steps.length, 'etapa', 'etapas')}</summary><ol>{t.steps.map((s, i) => <li key={i}>{i + 1}. {s.title}{s.approval && ' (aprovação)'}</li>)}</ol></details>
                <div><Button onClick={() => setEditing(t)}>Editar</Button></div>
              </article>
            ))}
          </div>
        )}
      </Loaded>
      {editing && <TemplateForm template={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} />}
    </>
  )
}

const NEW_STEP: Step = { title: '', description: '', days: 0, assigneeId: null, approval: false, anchor: 'START' }
const ANCHOR: [string, string][] = [['START:1', 'depois do início'], ['HIRED_ON:1', 'depois da admissão'], ['HIRED_ON:-1', 'antes da admissão'], ['TERMINATED_ON:1', 'depois do desligamento'], ['TERMINATED_ON:-1', 'antes do desligamento']]
/** Zero negativo guarda a escolha de "antes" enquanto a pessoa ainda digita o número. */
const sign = (days: number) => (days < 0 || Object.is(days, -0) ? -1 : 1)

function TemplateForm({ template, onClose }: { template?: Template; onClose: () => void }) {
  const users = useUsers()
  const [t, setT] = useState<Omit<Template, 'id'>>(() => { if (template) { const { id: _, ...rest } = template; return rest } return { name: '', description: '', active: true, steps: [NEW_STEP], fields: [], requestAssigneeId: null, requiredDocuments: [] } })
  const save = useSave(() => template ? api('PUT', '/process-templates/' + template.id, t) : api('POST', '/process-templates', t), 'Modelo salvo.', onClose)
  const options = useCategories().data?.filter((c) => c.active || t.requiredDocuments.includes(c.id)).map((c): [string, string] => [c.id, c.name]) ?? []
  const step = (i: number, part: Partial<Step>) => setT({ ...t, steps: t.steps.map((s, j) => (i === j ? { ...s, ...part } : s)) })
  const move = (i: number, j: number) => { const steps = [...t.steps]; [steps[i], steps[j]] = [steps[j]!, steps[i]!]; setT({ ...t, steps }) }
  return (
    <Dialog title={template ? 'Editar modelo' : 'Novo modelo'} onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <Input label="Nome" required maxLength={120} value={t.name} onChange={(e) => setT({ ...t, name: e.target.value })} />
        <Input label="Descrição" maxLength={1000} value={t.description} onChange={(e) => setT({ ...t, description: e.target.value })} />
        <h3>Etapas</h3>
        <ol className="step-editor">
          {t.steps.map((s, i) => (
            <li key={i}>
              <Input label={`Etapa ${i + 1}`} required maxLength={200} value={s.title} onChange={(e) => step(i, { title: e.target.value })} />
              <div className="grid">
                <Input label="Prazo, em dias" type="number" min={0} max={365} required value={Math.abs(s.days)} onChange={(e) => step(i, { days: sign(s.days) * Number(e.target.value) })} />
                <Select label="Contados" options={ANCHOR} value={`${s.anchor}:${sign(s.days)}`} onChange={(e) => { const [anchor, side] = e.target.value.split(':'); step(i, { anchor: anchor as Step['anchor'], days: Math.abs(s.days) * Number(side) }) }} />
                <Select label="Responsável" empty="Definir ao iniciar" options={users.data?.filter((u) => !s.approval || u.decides).map((u) => [u.id, u.name]) ?? []} value={s.assigneeId ?? ''} onChange={(e) => step(i, { assigneeId: e.target.value || null })} />
              </div>
              <Input label="Instruções" maxLength={5000} value={s.description} onChange={(e) => step(i, { description: e.target.value })} />
              <div className="actions">
                <label className="toggle"><input type="checkbox" checked={s.approval} onChange={(e) => step(i, { approval: e.target.checked, ...(e.target.checked && s.assigneeId && !users.data?.find((u) => u.id === s.assigneeId)?.decides ? { assigneeId: null } : {}) })} />É uma aprovação</label>
                <label className="toggle"><input type="checkbox" checked={s.strict ?? s.anchor === 'TERMINATED_ON'} onChange={(e) => step(i, { strict: e.target.checked })} />Não pode passar do dia</label>
                <Button kind="quiet" aria-label={`Subir etapa ${i + 1}`} disabled={i === 0} onClick={() => move(i, i - 1)}>↑</Button>
                <Button kind="quiet" aria-label={`Descer etapa ${i + 1}`} disabled={i === t.steps.length - 1} onClick={() => move(i, i + 1)}>↓</Button>
                <Button kind="quiet" disabled={t.steps.length === 1} onClick={() => setT({ ...t, steps: t.steps.filter((_, j) => j !== i) })}>Remover</Button>
              </div>
            </li>
          ))}
        </ol>
        <Button onClick={() => setT({ ...t, steps: [...t.steps, { ...NEW_STEP, days: t.steps.at(-1)?.days ?? 0, anchor: t.steps.at(-1)?.anchor ?? 'START' }] })}>Adicionar etapa</Button>
        <p className="field-hint">Prazo que cai em fim de semana ou feriado passa para o dia útil seguinte; com “Não pode passar do dia”, antecipa. Se a data da pessoa mudar no cadastro, o prazo acompanha.</p>
        <h3>Campos preenchidos ao iniciar</h3>
        <ul className="step-editor">
          {t.fields.map((f, i) => (
            <li key={i}><Input label={`Campo ${i + 1}`} required maxLength={100} value={f.label} onChange={(e) => setT({ ...t, fields: t.fields.map((x, j) => (i === j ? { ...x, label: e.target.value } : x)) })} />
              <div className="actions"><label className="toggle"><input type="checkbox" checked={f.required} onChange={(e) => setT({ ...t, fields: t.fields.map((x, j) => (i === j ? { ...x, required: e.target.checked } : x)) })} />Obrigatório</label>
                <label className="toggle"><input type="checkbox" checked={f.restricted} onChange={(e) => setT({ ...t, fields: t.fields.map((x, j) => (i === j ? { ...x, restricted: e.target.checked } : x)) })} />Só para quem pede, aprova ou gerencia</label>
                <Button kind="quiet" onClick={() => setT({ ...t, fields: t.fields.filter((_, j) => j !== i) })}>Remover</Button></div></li>
          ))}
        </ul>
        <Button onClick={() => setT({ ...t, fields: [...t.fields, { label: '', required: false, restricted: false }] })}>Adicionar campo</Button>
        {options.length > 0 && <CheckList legend="Documentos para concluir" hint="Sem eles, a última etapa não fecha. Valem os do processo e os do cadastro da pessoa que estejam na validade." options={options} value={t.requiredDocuments} onChange={(requiredDocuments) => setT({ ...t, requiredDocuments })} />}
        <Select label="Quem recebe os pedidos" empty="Não aceita pedidos" options={users.data?.filter((u) => u.decides || !t.steps.some((s) => s.approval && !s.assigneeId)).map((u) => [u.id, u.name]) ?? []} hint="Com alguém escolhido, qualquer pessoa com acesso a tarefas pode pedir este processo." value={t.requestAssigneeId ?? ''} onChange={(e) => setT({ ...t, requestAssigneeId: e.target.value || null })} />
        <label className="toggle"><input type="checkbox" checked={t.active} onChange={(e) => setT({ ...t, active: e.target.checked })} />Disponível para iniciar processos</label>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar modelo</Button><Button onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

/** Quadro da página de uma pessoa. */
export function PersonWork({ person }: { person: { id: string; name: string } }) {
  const can = useCan()
  const navigate = useNavigate()
  const [open, setOpen] = useState<'task' | 'process' | null>(null)
  const tasks = useApi<{ items: TaskRow[]; total: number }>(`/tasks?scope=all&employee=${person.id}`)
  const processes = useApi<ProcessRow[]>(`/processes?employee=${person.id}`)
  const loose = tasks.data?.items.filter((t) => !t.processId) ?? []
  return (
    <section className="panel">
      <h2>Tarefas e processos</h2>
      <ul className="history">
        {processes.data?.map((p) => <li key={p.id}><Link to={'/processos/' + p.id}>{p.name}</Link><small>{p.done} de {p.steps} etapas{p.overdue && ' · atrasado'}</small></li>)}
        {loose.map((t) => <li key={t.id}><Link to={'/tarefas/' + t.id}>{t.title}</Link><small>{t.assignee ?? 'Ninguém'} · <Due t={t} /></small></li>)}
        {tasks.data && processes.data && loose.length + processes.data.length === 0 && <li className="muted">{can('TASKS_MANAGE') ? 'Nada em aberto.' : 'Nada em aberto com você. Pode haver tarefas de outras pessoas.'}</li>}
      </ul>
      <div className="actions"><Button onClick={() => setOpen('task')}>Nova tarefa</Button>{can('TASKS_MANAGE') && <Button onClick={() => setOpen('process')}>Iniciar processo</Button>}</div>
      {open === 'task' && <TaskForm employee={person} onClose={() => setOpen(null)} onSaved={() => setOpen(null)} />}
      {open === 'process' && <StartProcess employee={person} onClose={() => setOpen(null)} onStarted={(id) => navigate('/processos/' + id)} />}
    </section>
  )
}

export function MyWork() {
  return (
    <section>
      <h2>Meu trabalho</h2>
      <Loaded query={useApi<{ mine: number; overdue: number; today: number; approvals: number; processes: number }>('/tasks/summary')}>
        {(s) => (
          <div className="headline work">
            <Link to="/tarefas"><b><Count value={s.mine} /></b><span>{s.mine === 1 ? 'tarefa minha' : 'tarefas minhas'}</span></Link>
            <Link to="/tarefas?overdue=true"><b className={s.overdue ? 'late' : ''}><Count value={s.overdue} /></b><span>{s.overdue === 1 ? 'atrasada' : 'atrasadas'}</span></Link>
            <Link to={`/tarefas?from=${today()}&to=${today()}`}><b><Count value={s.today} /></b><span>{s.today === 1 ? 'vence hoje' : 'vencem hoje'}</span></Link>
            {s.approvals > 0 && <Link to="/tarefas?approval=true"><b><Count value={s.approvals} /></b><span>{s.approvals === 1 ? 'aprovação à minha espera' : 'aprovações à minha espera'}</span></Link>}
            <Link to="/processos"><b><Count value={s.processes} /></b><span>{s.processes === 1 ? 'processo em andamento' : 'processos em andamento'}</span></Link>
          </div>
        )}
      </Loaded>
    </section>
  )
}

export interface Inbox { items: { id: number; text: string; employee: string | null; link: string; createdAt: string; read: boolean }[]; unread: number }
export const useInbox = (enabled: boolean) => useQuery({ queryKey: ['/notifications'], queryFn: () => api<Inbox>('GET', '/notifications'), enabled, refetchInterval: 60_000 })

export function NotificationsPage() {
  const inbox = useInbox(true)
  const read = useSave((last: number) => api('POST', '/notifications/read/' + last))
  return (
    <Loaded query={inbox}>
      {({ items, unread }) => (
        <>
          <PageHead title="Avisos">{unread > 0 && <Button busy={read.isPending} onClick={() => read.mutate(items[0]!.id)}>Marcar como lidos</Button>}</PageHead>
          {items.length === 0 ? <Empty title="Nenhum aviso"><p>Tarefas novas, prazos, aprovações e comentários aparecem aqui.</p></Empty> : (
            <ul className="attention notices">{items.map((n) => <li key={n.id} className={n.read ? 'read' : ''}><Link to={n.link}><b>{n.text}</b><span>{n.employee && `${n.employee} · `}{ago(n.createdAt)}{!n.read && ' · não lido'}</span></Link></li>)}</ul>
          )}
        </>
      )}
    </Loaded>
  )
}
