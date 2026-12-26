import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { api, useApi, useCan, useSave } from '../api'
import { ago, formatDate, formatDateTime, plural } from '../format'
import { Button, CheckList, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, Status } from '../ui'

export interface TaskRow {
  id: string; title: string; status: string; priority: string; dueOn: string | null; overdue: boolean; approval: boolean; decision: string | null; blocked: boolean
  assigneeId: string | null; assignee: string | null; employeeId: string | null; employee: string | null; processId: string | null; process: string | null; step: number | null
  items: number; itemsDone: number
}
interface Item { text: string; done: boolean }
interface Detail {
  task: TaskRow; description: string; recurrence: string; createdBy: string; creator: string; createdAt: string; participants: string[]; items: Item[]
  events: { kind: string; body: string; actor: string; createdAt: string }[]; canEdit: boolean; canWork: boolean; canDecide: boolean
}
interface ProcessRow {
  id: string; name: string; template: string | null; status: string; employeeId: string | null; employee: string | null; starter: string | null; startedAt: string; finishedAt: string | null
  steps: number; done: number; nextDue: string | null; overdue: boolean
}
interface Step { title: string; description: string; days: number; assigneeId: string | null; approval: boolean }
interface Template { id: string; name: string; description: string; active: boolean; steps: Step[]; fields: { label: string; required: boolean }[] }
interface User { id: string; name: string }

const STATE: Record<string, string> = { TODO: 'Não iniciada', DOING: 'Em andamento', WAITING: 'Aguardando terceiros', REVIEW: 'Em revisão', DONE: 'Concluída', CANCELLED: 'Cancelada' }
const PRIORITY: Record<string, string> = { LOW: 'Baixa', NORMAL: 'Normal', HIGH: 'Alta', URGENT: 'Urgente' }
const RECURRENCE: Record<string, string> = { NONE: 'Não se repete', WEEKLY: 'Toda semana', MONTHLY: 'Todo mês', YEARLY: 'Todo ano' }
const PROCESS: Record<string, string> = { OPEN: 'Em andamento', DONE: 'Concluído', REJECTED: 'Recusado', CANCELLED: 'Cancelado' }
const EVENT: Record<string, string> = { CREATED: 'criou a tarefa', EDITED: 'alterou a tarefa', APPROVED: 'aprovou', REJECTED: 'recusou' }

const useUsers = () => useApi<User[]>('/tasks/people')
const today = () => { const d = new Date(); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}` }
const tone = (t: TaskRow) => (t.decision === 'REJECTED' || t.overdue ? 'warn' : t.status === 'DONE' ? 'ok' : t.status === 'DOING' || t.status === 'REVIEW' ? 'ok' : 'off')
const label = (t: TaskRow) => (t.decision === 'APPROVED' ? 'Aprovada' : t.decision === 'REJECTED' ? 'Recusada' : t.blocked && t.status === 'TODO' ? 'Espera aprovação' : STATE[t.status])
const Due = ({ t }: { t: Pick<TaskRow, 'dueOn' | 'overdue'> }) => t.dueOn ? <span className={t.overdue ? 'late' : ''}>{formatDate(t.dueOn)}{t.overdue && ' · atrasada'}</span> : <>Sem prazo</>

export function TaskTable({ items }: { items: TaskRow[] }) {
  return (
    <div className="table-wrap">
      <table>
        <thead><tr><th>Tarefa</th><th>Responsável</th><th>Prazo</th><th>Prioridade</th><th>Situação</th></tr></thead>
        <tbody>
          {items.map((t) => (
            <tr key={t.id}>
              <td><Link to={'/tarefas/' + t.id}><b>{t.title}</b></Link><small>{[t.process, t.employee, t.items > 0 && `${t.itemsDone} de ${t.items} subtarefas`].filter(Boolean).join(' · ')}</small></td>
              <td>{t.assignee ?? 'Ninguém'}</td><td><Due t={t} /></td>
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
  const [params, setParams] = useSearchParams()
  const [adding, setAdding] = useState(false)
  const navigate = useNavigate()
  const set = (name: string, value: string) => setParams((p) => { if (value) p.set(name, value); else p.delete(name); if (name !== 'page') p.delete('page'); return p }, { replace: true })
  const path = '/tasks?' + params
  const query = useQuery({ queryKey: [path], queryFn: () => api<{ items: TaskRow[]; total: number }>('GET', path), placeholderData: keepPreviousData })
  const page = Number(params.get('page') ?? 0)
  return (
    <>
      <PageHead title="Tarefas"><Button kind="primary" onClick={() => setAdding(true)}>Nova tarefa</Button></PageHead>
      <div className="filters">
        <Select label="Mostrar" options={[['mine', 'Minhas tarefas'], ['all', can('TASKS_MANAGE') ? 'Todas' : 'Todas de que participo']]} value={params.get('scope') ?? 'mine'} onChange={(e) => set('scope', e.target.value)} />
        <Select label="Situação" options={[['open', 'Abertas'], ['closed', 'Encerradas'], ['any', 'Todas']]} value={params.get('state') ?? 'open'} onChange={(e) => set('state', e.target.value)} />
        {params.get('scope') === 'all' && <Select label="Responsável" empty="Qualquer pessoa" options={users.data?.map((u) => [u.id, u.name]) ?? []} value={params.get('assignee') ?? ''} onChange={(e) => set('assignee', e.target.value)} />}
        <label className="toggle"><input type="checkbox" checked={params.get('overdue') === 'true'} onChange={(e) => set('overdue', e.target.checked ? 'true' : '')} />Atrasadas</label>
      </div>
      <Loaded query={query}>
        {({ items, total }) => total === 0 ? <Empty title="Nenhuma tarefa aqui"><p>Crie uma tarefa ou inicie um processo.</p></Empty> : (
          <>
            <p className="count">{plural(total, 'tarefa', 'tarefas')}</p>
            <TaskTable items={items} />
            {total > 50 && <nav className="pager" aria-label="Páginas"><Button disabled={page === 0} onClick={() => set('page', page > 1 ? String(page - 1) : '')}>Anterior</Button><span>Página {page + 1} de {Math.ceil(total / 50)}</span><Button disabled={(page + 1) * 50 >= total} onClick={() => set('page', String(page + 1))}>Próxima</Button></nav>}
          </>
        )}
      </Loaded>
      {adding && <TaskForm onClose={() => setAdding(false)} onSaved={(id) => navigate('/tarefas/' + id)} />}
    </>
  )
}

interface FormValues { title: string; description: string; priority: string; dueOn: string; recurrence: string; assigneeId: string; items: string }

export function TaskForm({ detail, employee, onClose, onSaved }: { detail?: Detail; employee?: { id: string; name: string }; onClose: () => void; onSaved: (id: string) => void }) {
  const users = useUsers()
  const [participants, setParticipants] = useState(detail?.participants ?? [])
  const form = useForm<FormValues>({ defaultValues: { title: detail?.task.title ?? '', description: detail?.description ?? '', priority: detail?.task.priority ?? 'NORMAL', dueOn: detail?.task.dueOn ?? '', recurrence: detail?.recurrence ?? 'NONE', items: detail?.items.map((i) => i.text).join('\n') ?? '' }, values: undefined })
  const save = useSave(async ({ items, dueOn, assigneeId, ...v }: FormValues) => {
    const done = new Set(detail?.items.filter((i) => i.done).map((i) => i.text))
    const body = {
      ...v, dueOn: dueOn || null, assigneeId: assigneeId || null, participants, employeeId: detail ? detail.task.employeeId : employee?.id ?? null, approval: detail?.task.approval ?? false,
      items: items.split('\n').map((t) => t.trim()).filter(Boolean).map((text) => ({ text, done: done.has(text) })),
    }
    return detail ? (await api('PUT', '/tasks/' + detail.task.id, body), detail.task.id) : (await api<{ id: string }>('POST', '/tasks', body)).id
  }, detail ? 'Tarefa atualizada.' : 'Tarefa criada.', onSaved)
  return (
    <Dialog title={detail ? 'Editar tarefa' : 'Nova tarefa'} onClose={onClose}>
      <Loaded query={users}>
        {(list) => (
          <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
            {employee && <p className="note">Sobre {employee.name}</p>}
            <Input label="Título" required maxLength={200} autoFocus {...form.register('title')} />
            <Field label="Descrição">{(ids) => <textarea rows={3} maxLength={5000} {...ids} {...form.register('description')} />}</Field>
            <div className="grid">
              <Select label="Responsável" empty="Ninguém ainda" options={list.map((u) => [u.id, u.name])} defaultValue={detail?.task.assigneeId ?? ''} {...form.register('assigneeId', { value: detail?.task.assigneeId ?? '' })} />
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
  const [comment, setComment] = useState('')
  const status = useSave((s: string) => api('POST', `/tasks/${t.id}/status`, { status: s }))
  const items = useSave((list: Item[]) => api('PUT', `/tasks/${t.id}/items`, list))
  const decide = useSave((approved: boolean) => api('POST', `/tasks/${t.id}/decision`, { approved, comment }), undefined, () => setComment(''))
  const send = useSave(() => api('POST', `/tasks/${t.id}/comments`, { body: comment }), undefined, () => setComment(''))
  const open = t.status !== 'DONE' && t.status !== 'CANCELLED'
  const shown = items.isPending ? items.variables : d.items
  return (
    <>
      <Link className="back" to={t.processId ? '/processos/' + t.processId : '/tarefas'}>← {t.process ?? 'Tarefas'}</Link>
      <PageHead title={t.title} lead={<><Status tone={tone(t)}>{label(t)}</Status> {t.approval && 'Aprovação'}</>}>{d.canEdit && <Button onClick={() => setEditing(true)}>Editar</Button>}</PageHead>
      {t.blocked && open && <p className="note">Esta etapa espera uma aprovação anterior no processo.</p>}
      <div className="split">
        <div>
          {(d.description || d.items.length > 0) && (
            <section className="panel">
              {d.description && <p className="prose">{d.description}</p>}
              {d.items.length > 0 && <><h2>Subtarefas</h2><ul>{shown.map((i, n) => <li key={n}><label className="toggle"><input type="checkbox" checked={i.done} disabled={!d.canWork || !open} onChange={(e) => items.mutate(shown.map((x, m) => (m === n ? { ...x, done: e.target.checked } : x)))} />{i.text}</label></li>)}</ul></>}
              <ErrorNote error={items.error} />
            </section>
          )}
          <section className="panel">
            <h2>Andamento</h2>
            <ul className="history">
              {d.events.map((e, i) => (
                <li key={i}>
                  <p><b>{e.actor}</b> {e.kind === 'COMMENT' ? 'comentou' : e.kind === 'STATUS' ? `mudou para ${e.body}` : e.kind === 'ASSIGNED' ? `passou para ${e.body}` : e.kind === 'DUE' ? (e.body ? `mudou o prazo para ${formatDate(e.body)}` : 'retirou o prazo') : EVENT[e.kind]}</p>
                  {(e.kind === 'COMMENT' || e.kind === 'REJECTED' || e.kind === 'APPROVED') && e.body && <p className="prose">{e.body}</p>}
                  <small title={formatDateTime(e.createdAt)}>{ago(e.createdAt)}</small>
                </li>
              ))}
            </ul>
            <Field label={d.canDecide ? 'Comentário da decisão' : 'Comentário'} hint={d.canDecide ? 'Obrigatório para recusar.' : undefined}>{(ids) => <textarea rows={3} maxLength={2000} value={comment} onChange={(e) => setComment(e.target.value)} {...ids} />}</Field>
            <ErrorNote error={decide.error ?? send.error} />
            <div className="form-actions">
              {d.canDecide && <><Button kind="primary" busy={decide.isPending} onClick={() => decide.mutate(true)}>Aprovar</Button><Button kind="danger" busy={decide.isPending} onClick={() => decide.mutate(false)}>Recusar</Button></>}
              <Button disabled={!comment.trim()} busy={send.isPending} onClick={() => send.mutate(undefined)}>Comentar</Button>
            </div>
          </section>
        </div>
        <section className="panel">
          {d.canWork && <Select label="Situação" value={t.status} disabled={status.isPending} options={Object.entries(STATE).filter(([s]) => !(t.approval && s === 'DONE'))} onChange={(e) => status.mutate(e.target.value)} />}
          <ErrorNote error={status.error} />
          <dl className="sheet">
            <dt>Responsável</dt><dd>{t.assignee ?? 'Ninguém'}</dd><dt>Prazo</dt><dd><Due t={t} /></dd><dt>Prioridade</dt><dd>{PRIORITY[t.priority]}</dd>
            {d.recurrence !== 'NONE' && <><dt>Repetição</dt><dd>{RECURRENCE[d.recurrence]}</dd></>}
            {t.employeeId && <><dt>Colaborador</dt><dd><Link to={'/pessoas/' + t.employeeId}>{t.employee}</Link></dd></>}
            {d.participants.length > 0 && <><dt>Participantes</dt><dd>{d.participants.map((p) => users.data?.find((u) => u.id === p)?.name).filter(Boolean).join(', ')}</dd></>}
            <dt>Criada por</dt><dd>{d.creator}, {ago(d.createdAt)}</dd>
          </dl>
        </section>
      </div>
      {editing && <TaskForm detail={d} onClose={() => setEditing(false)} onSaved={() => setEditing(false)} />}
    </>
  )
}

export function Calendar() {
  const can = useCan()
  const [params, setParams] = useSearchParams()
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
                  {list.length > 4 && <small>Mais {list.length - 4}</small>}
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
        {(list) => list.length === 0 ? <Empty title={closed ? 'Nenhum processo encerrado' : 'Nenhum processo em andamento'}><p>Admissão, desligamento, férias e fechamentos já têm modelos prontos.</p></Empty> : <ProcessList items={list} />}
      </Loaded>
      {starting && <StartProcess onClose={() => setStarting(false)} onStarted={(id) => navigate('/processos/' + id)} />}
    </>
  )
}

export function StartProcess({ employee, onClose, onStarted }: { employee?: { id: string; name: string }; onClose: () => void; onStarted: (id: string) => void }) {
  const can = useCan()
  const templates = useApi<Template[]>('/process-templates')
  const users = useUsers()
  const [search, setSearch] = useState('')
  const [person, setPerson] = useState(employee)
  const found = useApi<{ items: { id: string; fullName: string }[] }>('/people?q=' + encodeURIComponent(search), can('PEOPLE_VIEW') && search.length > 1 && !person)
  const form = useForm<{ templateId: string; name: string; assigneeId: string; startOn: string; fields: string[] }>({ defaultValues: { startOn: today(), assigneeId: '', fields: [] } })
  const template = templates.data?.find((t) => t.id === form.watch('templateId'))
  const start = useSave((v: { templateId: string; name: string; assigneeId: string; startOn: string; fields: string[] }) => api<{ id: string }>('POST', '/processes', {
    ...v, name: v.name || (template && person ? `${template.name}: ${person.name}` : ''), assigneeId: v.assigneeId || null, employeeId: person?.id ?? null,
    fields: Object.fromEntries(template!.fields.map((f, i) => [f.label, v.fields[i] ?? ''])),
  }), 'Processo iniciado.', ({ id }) => onStarted(id))
  return (
    <Dialog title="Iniciar processo" onClose={onClose}>
      <Loaded query={templates}>
        {(list) => (
          <form onSubmit={form.handleSubmit((v) => start.mutate(v))}>
            <Select label="Modelo" required empty="Escolha…" options={list.filter((t) => t.active).map((t) => [t.id, t.name])} {...form.register('templateId')} />
            {person ? <p className="note">Sobre {person.name}{!employee && <> <Button kind="quiet" onClick={() => setPerson(undefined)}>Trocar</Button></>}</p> : can('PEOPLE_VIEW') && (
              <div><Input label="Colaborador" type="search" placeholder="Busque pelo nome ou matrícula" hint="Opcional." value={search} onChange={(e) => setSearch(e.target.value)} />
                {search.length > 1 && found.data && <ul className="choices">{found.data.items.slice(0, 5).map((p) => <li key={p.id}><Button kind="quiet" onClick={() => setPerson({ id: p.id, name: p.fullName })}>{p.fullName}</Button></li>)}{found.data.items.length === 0 && <li>Ninguém encontrado.</li>}</ul>}</div>
            )}
            {template?.fields.map((f, i) => <Input key={f.label} label={f.label} required={f.required} maxLength={1000} {...form.register(`fields.${i}`)} />)}
            <div className="grid">
              <Input label="Início" type="date" required {...form.register('startOn')} />
              <Select label="Responsável padrão" empty="Eu" options={users.data?.map((u) => [u.id, u.name]) ?? []} hint="Para as etapas sem responsável no modelo." {...form.register('assigneeId')} />
            </div>
            <Input label="Nome do processo" maxLength={200} placeholder={template ? template.name + (person ? ': ' + person.name : '') : ''} hint="Opcional." {...form.register('name')} />
            {template && <p className="muted">{plural(template.steps.length, 'etapa', 'etapas')}: {template.steps.map((s) => s.title).join(', ')}.</p>}
            <ErrorNote error={start.error} />
            <div className="form-actions"><Button type="submit" kind="primary" busy={start.isPending}>Iniciar</Button><Button onClick={onClose}>Cancelar</Button></div>
          </form>
        )}
      </Loaded>
    </Dialog>
  )
}

export function ProcessPage() {
  const { id } = useParams()
  const can = useCan()
  const cancel = useSave(() => api('POST', `/processes/${id}/cancel`), 'Processo cancelado.')
  return (
    <Loaded query={useApi<{ process: ProcessRow; fields: Record<string, string>; steps: TaskRow[] }>('/processes/' + id)}>
      {({ process: p, fields, steps }) => (
        <>
          <Link className="back" to="/processos">← Processos</Link>
          <PageHead title={p.name} lead={<><Status tone={p.status === 'OPEN' || p.status === 'DONE' ? 'ok' : 'off'}>{PROCESS[p.status]}</Status> <Progress p={p} /></>}>
            {can('TASKS_MANAGE') && p.status === 'OPEN' && <Button kind="danger" busy={cancel.isPending} onClick={() => confirm('Cancelar o processo e as etapas em aberto?') && cancel.mutate(undefined)}>Cancelar processo</Button>}
          </PageHead>
          <ErrorNote error={cancel.error} />
          <dl className="sheet wide">
            {p.employeeId && <><dt>Colaborador</dt><dd><Link to={'/pessoas/' + p.employeeId}>{p.employee}</Link></dd></>}
            <dt>Iniciado</dt><dd>{formatDateTime(p.startedAt)}{p.starter && ` por ${p.starter}`}</dd>{p.finishedAt && <><dt>Encerrado</dt><dd>{formatDateTime(p.finishedAt)}</dd></>}
            {Object.entries(fields).map(([k, v]) => <div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}
          </dl>
          <section>
            <h2>Etapas</h2>
            <ol className="steps">
              {steps.map((t) => (
                <li key={t.id} className={t.status === 'DONE' && t.decision !== 'REJECTED' ? 'done' : ''}><Link to={'/tarefas/' + t.id}><b>{t.title}</b> <Status tone={tone(t)}>{label(t)}</Status><span>{t.assignee ?? 'Ninguém'} · <Due t={t} />{t.approval && ' · aprovação'}</span></Link></li>
              ))}
            </ol>
          </section>
        </>
      )}
    </Loaded>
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
                <header><h2>{t.name}</h2>{!t.active && <Status tone="off">Inativo</Status>}</header>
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

function TemplateForm({ template, onClose }: { template?: Template; onClose: () => void }) {
  const users = useUsers()
  const [t, setT] = useState<Omit<Template, 'id'>>(() => { if (template) { const { id: _, ...rest } = template; return rest } return { name: '', description: '', active: true, steps: [{ title: '', description: '', days: 0, assigneeId: null, approval: false }], fields: [] } })
  const save = useSave(() => template ? api('PUT', '/process-templates/' + template.id, t) : api('POST', '/process-templates', t), 'Modelo salvo.', onClose)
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
                <Input label="Prazo, em dias do início" type="number" min={0} max={3650} required value={s.days} onChange={(e) => step(i, { days: Number(e.target.value) })} />
                <Select label="Responsável" empty="Definir ao iniciar" options={users.data?.map((u) => [u.id, u.name]) ?? []} value={s.assigneeId ?? ''} onChange={(e) => step(i, { assigneeId: e.target.value || null })} />
              </div>
              <div className="actions">
                <label className="toggle"><input type="checkbox" checked={s.approval} onChange={(e) => step(i, { approval: e.target.checked })} />É uma aprovação</label>
                <Button kind="quiet" aria-label={`Subir etapa ${i + 1}`} disabled={i === 0} onClick={() => move(i, i - 1)}>↑</Button>
                <Button kind="quiet" aria-label={`Descer etapa ${i + 1}`} disabled={i === t.steps.length - 1} onClick={() => move(i, i + 1)}>↓</Button>
                <Button kind="quiet" disabled={t.steps.length === 1} onClick={() => setT({ ...t, steps: t.steps.filter((_, j) => j !== i) })}>Remover</Button>
              </div>
            </li>
          ))}
        </ol>
        <Button onClick={() => setT({ ...t, steps: [...t.steps, { title: '', description: '', days: t.steps[t.steps.length - 1]?.days ?? 0, assigneeId: null, approval: false }] })}>Adicionar etapa</Button>
        <h3>Campos preenchidos ao iniciar</h3>
        <ul className="step-editor">
          {t.fields.map((f, i) => (
            <li key={i}><Input label={`Campo ${i + 1}`} required maxLength={100} value={f.label} onChange={(e) => setT({ ...t, fields: t.fields.map((x, j) => (i === j ? { ...x, label: e.target.value } : x)) })} />
              <div className="actions"><label className="toggle"><input type="checkbox" checked={f.required} onChange={(e) => setT({ ...t, fields: t.fields.map((x, j) => (i === j ? { ...x, required: e.target.checked } : x)) })} />Obrigatório</label>
                <Button kind="quiet" onClick={() => setT({ ...t, fields: t.fields.filter((_, j) => j !== i) })}>Remover</Button></div></li>
          ))}
        </ul>
        <Button onClick={() => setT({ ...t, fields: [...t.fields, { label: '', required: false }] })}>Adicionar campo</Button>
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
        {tasks.data && processes.data && loose.length + processes.data.length === 0 && <li className="muted">Nada em aberto.</li>}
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
            <Link to="/tarefas"><b>{s.mine}</b><span>{s.mine === 1 ? 'tarefa minha' : 'tarefas minhas'}</span></Link>
            <Link to="/tarefas?overdue=true"><b className={s.overdue ? 'late' : ''}>{s.overdue}</b><span>{s.overdue === 1 ? 'atrasada' : 'atrasadas'}</span></Link>
            <Link to={`/tarefas?from=${today()}&to=${today()}`}><b>{s.today}</b><span>{s.today === 1 ? 'vence hoje' : 'vencem hoje'}</span></Link>
            {s.approvals > 0 && <Link to="/tarefas"><b>{s.approvals}</b><span>{s.approvals === 1 ? 'aprovação à minha espera' : 'aprovações à minha espera'}</span></Link>}
            <Link to="/processos"><b>{s.processes}</b><span>{s.processes === 1 ? 'processo em andamento' : 'processos em andamento'}</span></Link>
          </div>
        )}
      </Loaded>
    </section>
  )
}

export interface Inbox { items: { id: number; text: string; link: string; createdAt: string; read: boolean }[]; unread: number }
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
            <ul className="attention notices">{items.map((n) => <li key={n.id} className={n.read ? 'read' : ''}><Link to={n.link}><b>{n.text}</b><span>{ago(n.createdAt)}{!n.read && ' · não lido'}</span></Link></li>)}</ul>
          )}
        </>
      )}
    </Loaded>
  )
}
