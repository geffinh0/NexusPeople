import { useState } from 'react'
import { api, useApi, useCan, useSave, useStructure, type Person, type Source, type StructureKind } from '../api'
import { BulkStatus, useBulk, type Selection, type Target } from '../bulk'
import { formatDate, plural, today } from '../format'
import { useAddress } from '../params'
import { Button, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select } from '../ui'
import { PLACEMENT, SourceSelect, ValueInput, FIELDS } from './People'
import { FieldInputs, type CustomField } from './Tasks'

type Action = 'change' | 'vacation' | 'process' | 'task' | 'resolve'
const TITLE: Record<Action, string> = { change: 'Alterar um dado', vacation: 'Registrar férias', process: 'Iniciar processo', task: 'Criar tarefa', resolve: 'Resolver divergências' }

export function PeopleActions({ onPick }: { onPick: (a: Action) => void }) {
  const can = useCan()
  const list: Action[] = [...(can('PEOPLE_EDIT') ? ['change', 'vacation'] as const : []), ...(can('TASKS_MANAGE') ? ['process'] as const : []), ...(can('TASKS_USE') ? ['task'] as const : []), ...(can('PEOPLE_RESOLVE') ? ['resolve'] as const : [])]
  return <>{list.map((a) => <Button key={a} onClick={() => onPick(a)}>{TITLE[a]}</Button>)}</>
}

/** A lista de quem será afetado fica congelada ao abrir; quem já foi feito sai da seleção. */
export function PeopleDialog({ action, selection, onClose }: { action: Action; selection: Selection; onClose: () => void }) {
  const [targets] = useState(selection.list)
  const bulk = useBulk()
  const run = async (each: (t: Target) => Promise<unknown>) => {
    const result = await bulk.run(targets.filter((t) => selection.has(t.id)), async (t) => { await each(t); selection.toggle([t], false) })
    if (result && result.failed.length === 0 && !result.stopped) onClose()
  }
  const left = targets.filter((t) => selection.has(t.id)).length
  const Form = { change: ChangeForm, vacation: VacationForm, process: ProcessForm, task: TaskForm, resolve: ResolveForm }[action]
  return (
    <Dialog title={`${TITLE[action]} de ${plural(targets.length, 'pessoa', 'pessoas')}`} onClose={() => { if (!bulk.busy) onClose() }}>
      <details className="absent"><summary>Ver quem será afetado</summary><ul>{targets.map((t) => <li key={t.id}>{t.name}</li>)}</ul></details>
      <Form run={run} busy={bulk.busy} status={<BulkStatus bulk={bulk} />} submit={(text) => (
        <div className="form-actions"><Button type="submit" kind="primary" busy={bulk.busy} disabled={left === 0}>{bulk.outcome && left < targets.length ? `Tentar de novo nas ${left} que faltam` : text}</Button><Button kind="quiet" disabled={bulk.busy} onClick={onClose}>Fechar</Button></div>)} />
    </Dialog>
  )
}
interface FormProps { run: (each: (t: Target) => Promise<unknown>) => void; busy: boolean; status: React.ReactNode; submit: (text: string) => React.ReactNode }

/** Só campos que costumam mudar para várias pessoas de uma vez. Salário muda pela folha ou pessoa a pessoa. */
const shared = () => [...PLACEMENT, 'WORK_SCHEDULE', 'MANAGER', 'MEDICAL_EXAM_DUE']

function ChangeForm({ run, status, submit }: FormProps) {
  const sources = useApi<Source[]>('/sources')
  const [v, setV] = useState({ field: 'DEPARTMENT', value: '', effectiveOn: today(), reason: '', sourceId: '' })
  const dated = v.field !== 'MEDICAL_EXAM_DUE'
  return (
    <Loaded query={sources}>{(list) => {
      const sourceId = v.sourceId || list.find((s) => s.builtin)!.id
      return (
        <form onSubmit={(e) => { e.preventDefault(); run((t) => api('PUT', `/people/${t.id}/values`, { sourceId, values: { [v.field]: v.value }, effectiveOn: dated && v.effectiveOn !== today() ? v.effectiveOn : null, reason: v.reason || null })) }}>
          <Select label="Dado" options={shared().map((f) => [f, FIELDS.find((x) => x.field === f)!.label])} value={v.field} onChange={(e) => setV({ ...v, field: e.target.value, value: '' })} />
          <ValueInput key={v.field} field={v.field} required value={v.value} onChange={(e: React.ChangeEvent<HTMLInputElement & HTMLSelectElement>) => setV({ ...v, value: e.target.value })} />
          <SourceSelect sources={list} value={sourceId} onChange={(e) => setV({ ...v, sourceId: e.target.value })} />
          {dated && <Input label="Vale desde" type="date" required hint="Pode ser uma data futura: a mudança fica marcada no cadastro de cada pessoa." value={v.effectiveOn} onChange={(e) => setV({ ...v, effectiveOn: e.target.value })} />}
          <Input label="Motivo" maxLength={200} hint="Opcional. Fica no histórico." value={v.reason} onChange={(e) => setV({ ...v, reason: e.target.value })} />
          <p className="field-hint">Se outra fonte for a oficial deste dado, o valor dela continua valendo.</p>
          {status}{submit(v.effectiveOn > today() && dated ? 'Marcar mudança' : 'Alterar')}
        </form>)
    }}</Loaded>
  )
}

function VacationForm({ run, status, submit }: FormProps) {
  const [v, setV] = useState({ startsOn: '', days: '30', collective: true })
  return (
    <form onSubmit={(e) => { e.preventDefault(); run((t) => api('POST', `/people/${t.id}/vacations`, { number: null, startsOn: v.startsOn, days: Number(v.days), soldDays: 0, collective: v.collective })) }}>
      <div className="grid"><Input label="Início" type="date" required value={v.startsOn} onChange={(e) => setV({ ...v, startsOn: e.target.value })} />
        <Input label="Dias de descanso" type="number" min={5} max={30} required value={v.days} onChange={(e) => setV({ ...v, days: e.target.value })} /></div>
      <label className="toggle"><input type="checkbox" checked={v.collective} onChange={(e) => setV({ ...v, collective: e.target.checked })} />São férias coletivas: valem mesmo para quem ainda não completou o período</label>
      <p className="field-hint">Os dias saem do período mais antigo em aberto de cada pessoa. Quem já está fora nessas datas ou não tem dias suficientes aparece na lista do que não deu.</p>
      {status}{submit('Registrar férias')}
    </form>
  )
}

function ProcessForm({ run, status, submit }: FormProps) {
  const templates = useApi<{ id: string; name: string; active: boolean; fields: CustomField[] }[]>('/process-templates')
  const users = useApi<{ id: string; name: string }[]>('/tasks/people')
  const [v, setV] = useState({ templateId: '', startOn: today(), assigneeId: '', fields: {} as Record<string, string> })
  const template = templates.data?.find((t) => t.id === v.templateId)
  return (
    <form onSubmit={(e) => { e.preventDefault(); run((t) => api('POST', '/processes', { ...v, name: '', assigneeId: v.assigneeId || null, employeeId: t.id, repeat: false })) }}>
      <Select label="Modelo" required empty="Escolha…" options={templates.data?.filter((t) => t.active).map((t) => [t.id, t.name]) ?? []} value={v.templateId} onChange={(e) => setV({ ...v, templateId: e.target.value, fields: {} })} />
      {template && <FieldInputs fields={template.fields} values={v.fields} onChange={(fields) => setV({ ...v, fields })} />}
      <div className="grid"><Input label="Início" type="date" required value={v.startOn} onChange={(e) => setV({ ...v, startOn: e.target.value })} />
        <Select label="Responsável padrão" empty="Eu" options={users.data?.map((u) => [u.id, u.name]) ?? []} value={v.assigneeId} onChange={(e) => setV({ ...v, assigneeId: e.target.value })} /></div>
      <p className="field-hint">Um processo para cada pessoa. Quem já tem um igual em andamento não recebe outro.</p>
      <ErrorNote error={templates.error} />{status}{submit('Iniciar')}
    </form>
  )
}

function TaskForm({ run, status, submit }: FormProps) {
  const users = useApi<{ id: string; name: string }[]>('/tasks/people')
  const [v, setV] = useState({ title: '', description: '', dueOn: '', assigneeId: '' })
  return (
    <form onSubmit={(e) => { e.preventDefault(); run((t) => api('POST', '/tasks', { ...v, dueOn: v.dueOn || null, assigneeId: v.assigneeId || null, priority: 'NORMAL', recurrence: 'NONE', participants: [], items: [], employeeId: t.id, approval: false })) }}>
      <Input label="Título" required maxLength={200} hint="Não escreva o nome da pessoa: cada tarefa já fica ligada ao cadastro." value={v.title} onChange={(e) => setV({ ...v, title: e.target.value })} />
      <Field label="Descrição">{(ids) => <textarea rows={3} maxLength={5000} value={v.description} onChange={(e) => setV({ ...v, description: e.target.value })} {...ids} />}</Field>
      <div className="grid"><Input label="Prazo" type="date" value={v.dueOn} onChange={(e) => setV({ ...v, dueOn: e.target.value })} />
        <Select label="Responsável" empty="Ninguém ainda" options={users.data?.map((u) => [u.id, u.name]) ?? []} value={v.assigneeId} onChange={(e) => setV({ ...v, assigneeId: e.target.value })} /></div>
      {status}{submit('Criar tarefas')}
    </form>
  )
}

function ResolveForm({ run, status, submit }: FormProps) {
  const sources = useApi<Source[]>('/sources')
  const [source, setSource] = useState('')
  return (
    <form onSubmit={(e) => {
      e.preventDefault()
      run(async (t) => {
        const person = await api<Person>('GET', '/people/' + t.id)
        const fields = person.fields.filter((f) => f.conflict && f.claims.some((c) => c.sourceId === source))
        if (fields.length === 0) throw new Error('Esta fonte não informa os campos em divergência.')
        for (const f of fields) await api('POST', `/people/${t.id}/fields/${f.field}/resolve`, { sourceId: source })
      })
    }}>
      <Select label="Vale o que diz" required empty="Escolha a fonte" options={sources.data?.map((s) => [s.id, s.name]) ?? []} value={source} onChange={(e) => setSource(e.target.value)} />
      <p className="field-hint">Só muda os campos em divergência que esta fonte informa. Para resolver sempre assim, defina a fonte oficial do campo em Integrações.</p>
      {status}{submit('Resolver')}
    </form>
  )
}

interface Expected { id: string; fullName: string; registration: string | null; position: string | null; department: string | null; schedule: string | null; away: string | null }

export const useSchedules = () => useApi<string[]>('/people/schedules')

/** Lista de presença de um dia, pronta para imprimir e assinar. */
export function Attendance() {
  const [params, setParams] = useAddress()
  const structure = useStructure(), schedules = useSchedules()
  const set = (name: string, value: string) => setParams((p) => { if (value) p.set(name, value); else p.delete(name); return p }, { replace: true })
  const options = (kind: StructureKind): [string, string][] => structure.data?.[kind].map((i) => [i.id, i.name]) ?? []
  const day = params.get('dia') || today()
  const query = useApi<Expected[]>('/people/attendance?' + new URLSearchParams([['day', day], ...['department', 'unit', 'schedule'].flatMap((k) => (params.get(k) ? [[k, params.get(k)!]] : []))]))
  const printed = useSave(() => api('POST', '/reports/printed', { title: 'Lista de presença' }), undefined, () => print())
  const cut = [params.get('schedule'), options('DEPARTMENTS').find(([id]) => id === params.get('department'))?.[1], options('UNITS').find(([id]) => id === params.get('unit'))?.[1]].filter(Boolean).join(' · ')
  const total = query.data?.length ?? 0, away = query.data?.filter((p) => p.away).length ?? 0
  return (
    <div className="attendance">
      <PageHead title="Lista de presença" lead={<>{formatDate(day)}{cut && ` · ${cut}`}</>}><Button kind="primary" disabled={total === 0} busy={printed.isPending} onClick={() => printed.mutate(undefined)}>Imprimir</Button></PageHead>
      <div className="filters no-print">
        <Input label="Dia" type="date" value={day} onChange={(e) => set('dia', e.target.value)} />
        <Select label="Jornada ou turno" empty="Todas" options={schedules.data?.map((s) => [s, s]) ?? []} value={params.get('schedule') ?? ''} onChange={(e) => set('schedule', e.target.value)} />
        <Select label="Departamento" empty="Todos" options={options('DEPARTMENTS')} value={params.get('department') ?? ''} onChange={(e) => set('department', e.target.value)} />
        <Select label="Unidade" empty="Todas" options={options('UNITS')} value={params.get('unit') ?? ''} onChange={(e) => set('unit', e.target.value)} />
      </div>
      <ErrorNote error={printed.error} />
      <Loaded query={query}>
        {(list) => list.length === 0 ? <Empty title="Ninguém é esperado neste recorte"><p>A jornada vem do cadastro de cada pessoa. Folgas da escala não são conhecidas aqui.</p></Empty> : <>
          <p className="count">{plural(total - away, 'pessoa esperada', 'pessoas esperadas')}{away > 0 && `, ${away} em férias ou afastamento`}</p>
          <div className="table-wrap"><table>
            <thead><tr><th>Nome</th><th>Matrícula</th><th>Cargo</th><th>Jornada</th><th className="sign">Assinatura</th></tr></thead>
            <tbody>{list.map((p) => <tr key={p.id} className={p.away ? 'ignored' : ''}><td><b>{p.fullName}</b></td><td>{p.registration ?? '—'}</td><td>{p.position ?? '—'}</td><td>{p.schedule ?? '—'}</td><td className="sign">{p.away}</td></tr>)}</tbody>
          </table></div></>}
      </Loaded>
    </div>
  )
}
