import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { LayoutGrid, List } from 'lucide-react'
import { useEffect, useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate } from 'react-router'
import { useAddress } from '../params'
import { api, ApiError, useApi, useCan, useSave, useStructure, type FieldType, type Source, type StructureKind } from '../api'
import { ago, formatDate, parseMoney, plural, STATUS, STATUS_FILTER, STATUS_INPUT, statusTone, today } from '../format'
import { Avatar } from '../botany'
import { Pick, PickAll, SelectionBar, useSelection } from '../bulk'
import { PeopleActions, PeopleDialog, useSchedules } from './BulkPeople'
import { Button, Empty, ErrorNote, Input, Loaded, PageHead, Select, Status } from '../ui'

interface Row { id: string; fullName: string; status: string; hiredOn: string | null; department: string | null; unit: string | null; position: string | null; conflicts: number; sources: number; updatedAt: string; missing: string; differs: string }
const PAGE = 50
/** Filtros que só chegam por um indicador. */
const CONTEXT: [string, string[]][] = [['Admissão de', ['hiredFrom', 'hiredTo']], ['Desligamento de', ['terminatedFrom', 'terminatedTo']], ['No quadro em', ['onDate']], ['Um só cargo', ['position']], ['Sem data de admissão ou desligamento', ['undated']], ['Fora do último arquivo da fonte', ['absentFrom']]]

export function People() {
  const can = useCan()
  const [params, setParams] = useAddress()
  const structure = useStructure()
  const sources = useApi<Source[]>('/sources', can('SOURCES_VIEW') || can('PEOPLE_EDIT'))
  const [text, setText] = useState(params.get('q') ?? '')
  const set = (name: string, value: string) => setParams((p) => {
    if (value) p.set(name, value); else p.delete(name)
    if (name !== 'page') p.delete('page')
    return p
  }, { replace: true })
  useEffect(() => {
    if (text === (params.get('q') ?? '')) return
    const timer = setTimeout(() => set('q', text), 300)
    return () => clearTimeout(timer)
  }, [text])

  const path = '/people?' + params
  const query = useQuery({ queryKey: [path], queryFn: () => api<{ items: Row[]; total: number }>('GET', path), placeholderData: keepPreviousData })
  const page = Number(params.get('page') ?? 0)
  const [cards, setCards] = useState(localStorage.getItem('nexus-pessoas') === 'cartoes')
  const show = (value: boolean) => { setCards(value); localStorage.setItem('nexus-pessoas', value ? 'cartoes' : 'tabela') }
  const schedules = useSchedules()
  const selection = useSelection()
  const [action, setAction] = useState<Parameters<typeof PeopleDialog>[0]['action']>()
  const everyone = useSave(async () => {
    const found: Row[] = []
    for (let n = 0; n * PAGE < Math.min(query.data!.total, 500); n++) { const p = new URLSearchParams(params); p.set('page', String(n)); found.push(...(await api<{ items: Row[] }>('GET', '/people?' + p)).items) }
    selection.toggle(found.map((r) => ({ id: r.id, name: r.fullName })), true)
  })
  const picks = can('PEOPLE_EDIT') || can('TASKS_USE') || can('PEOPLE_RESOLVE')
  const filtered = [...params.keys()].some((k) => k !== 'page')
  const options = (kind: StructureKind): [string, string][] => structure.data?.[kind].map((i) => [i.id, i.name]) ?? []

  return (
    <>
      <PageHead title="Pessoas">{can('PEOPLE_EDIT') && <Link className="btn btn-primary" to="/pessoas/nova">Cadastrar colaborador</Link>}</PageHead>
      <div className="filters" role="search">
        <Input label="Buscar" type="search" placeholder="Nome, matrícula ou e-mail" value={text} onChange={(e) => setText(e.target.value)} />
        <Select label="Situação" empty="Todas" options={Object.entries(STATUS_FILTER)} value={params.get('status') ?? ''} onChange={(e) => set('status', e.target.value)} />
        <Select label="Departamento" empty="Todos" options={options('DEPARTMENTS')} value={params.get('department') ?? ''} onChange={(e) => set('department', e.target.value)} />
        <Select label="Unidade" empty="Todas" options={options('UNITS')} value={params.get('unit') ?? ''} onChange={(e) => set('unit', e.target.value)} />
        {!!schedules.data?.length && <Select label="Jornada" empty="Todas" options={schedules.data.map((s) => [s, s])} value={params.get('schedule') ?? ''} onChange={(e) => set('schedule', e.target.value)} />}
        {sources.data && <Select label="Fonte" empty="Todas" options={sources.data.map((s) => [s.id, s.name])} value={params.get('source') ?? ''} onChange={(e) => set('source', e.target.value)} />}
        {CONTEXT.filter(([, keys]) => keys.some((k) => params.get(k))).map(([text, keys]) => (
          <Button key={text} onClick={() => setParams((p) => { [...keys, 'page'].forEach((k) => p.delete(k)); return p })}>{text} {keys.map((k) => params.get(k)).filter(Boolean).map((v) => (/^\d{4}-/.test(v!) ? formatDate(v!) : '')).join(' a ')} ×</Button>
        ))}
        {params.get('importId') && <Button onClick={() => set('importId', '')}>Só desta importação ×</Button>}
        <label className="toggle"><input type="checkbox" checked={params.get('conflicts') === 'true'} onChange={(e) => set('conflicts', e.target.checked ? 'true' : '')} />Com divergência</label>
        <label className="toggle"><input type="checkbox" checked={params.get('incomplete') === 'true'} onChange={(e) => set('incomplete', e.target.checked ? 'true' : '')} />Incompletos</label>
      </div>
      <Loaded query={query}>
        {({ items, total }) => total === 0 ? (
          <Empty title={filtered ? 'Ninguém corresponde a esses filtros' : 'Nenhum colaborador ainda'}>
            {filtered && <Button onClick={() => { setText(''); setParams({}) }}>Limpar filtros</Button>}
          </Empty>
        ) : (
          <>
            <div className="count-line"><p className="count">{plural(total, 'colaborador', 'colaboradores')}</p>
              <div className="views" role="group" aria-label="Como mostrar"><button type="button" aria-pressed={!cards} onClick={() => show(false)}><List size={16} aria-hidden="true" />Tabela</button><button type="button" aria-pressed={cards} onClick={() => show(true)}><LayoutGrid size={16} aria-hidden="true" />Cartões</button></div></div>
            {picks && <SelectionBar selection={selection} label={['pessoa selecionada', 'pessoas selecionadas']} extra={selection.size < total && total > PAGE && total <= 500 && <Button kind="quiet" busy={everyone.isPending} onClick={() => everyone.mutate(undefined)}>Selecionar todas as {total}</Button>}><PeopleActions onPick={setAction} /></SelectionBar>}
            <ErrorNote error={everyone.error} />
            {cards ? (
              <ul className="people">{items.map((r) => (
                <li key={r.id}><Link to={'/pessoas/' + r.id}>
                  <Avatar id={r.id} name={r.fullName} large /><Status tone={statusTone(r.status)}>{STATUS[r.status]}</Status>
                  <span><b>{r.fullName}</b><small>{r.position ?? 'Cargo não informado'}</small><small>{[r.department, r.unit].filter(Boolean).join(', ') || 'Sem lotação'}</small>{r.conflicts > 0 && <small className="late">{plural(r.conflicts, 'divergência', 'divergências')}</small>}{params.get('incomplete') === 'true' && r.missing && <small className="late">Falta: {r.missing}</small>}</span>
                </Link></li>))}</ul>
            ) : <div className="table-wrap">
              <table>
                <thead><tr>{picks && <th className="pick-cell"><PickAll selection={selection} targets={items.map((r) => ({ id: r.id, name: r.fullName }))} /></th>}<th>Nome</th><th>Departamento</th><th>Unidade</th><th>Admissão</th><th>Situação</th><th>Fontes</th><th>Atualizado</th></tr></thead>
                <tbody>
                  {items.map((r) => (
                    <tr key={r.id}>
                      {picks && <td className="pick-cell"><Pick selection={selection} target={{ id: r.id, name: r.fullName }} /></td>}
                      <td><div className="named"><Avatar id={r.id} name={r.fullName} /><div><Link to={'/pessoas/' + r.id}><b>{r.fullName}</b></Link><small>{r.position ?? 'Cargo não informado'}</small>{params.get('incomplete') === 'true' && r.missing && <small className="late">Falta: {r.missing}</small>}</div></div></td>
                      <td>{r.department ?? '—'}</td><td>{r.unit ?? '—'}</td><td>{r.hiredOn ? formatDate(r.hiredOn) : '—'}</td>
                      <td><Status tone={statusTone(r.status)}>{STATUS[r.status]}</Status></td>
                      <td>{r.sources} {r.conflicts > 0 && <Status tone="warn">{plural(r.conflicts, 'divergência', 'divergências')}</Status>}{r.conflicts > 0 && <small>{r.differs}</small>}</td>
                      <td>{ago(r.updatedAt)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>}
            {total > PAGE && (
              <nav className="pager" aria-label="Páginas">
                <Button disabled={page === 0} onClick={() => set('page', page > 1 ? String(page - 1) : '')}>Anterior</Button>
                <span>Página {page + 1} de {Math.ceil(total / PAGE)}</span>
                <Button disabled={(page + 1) * PAGE >= total} onClick={() => set('page', String(page + 1))}>Próxima</Button>
              </nav>
            )}
          </>
        )}
      </Loaded>
      {action && <PeopleDialog action={action} selection={selection} onClose={() => setAction(undefined)} />}
    </>
  )
}

export const FIELDS: { field: string; label: string; type: FieldType; sensitive?: boolean; kind?: StructureKind; group?: string }[] = [
  { field: 'FULL_NAME', label: 'Nome completo', type: 'TEXT' }, { field: 'CPF', label: 'CPF', type: 'CPF', sensitive: true },
  { field: 'EMAIL', label: 'E-mail corporativo', type: 'EMAIL' }, { field: 'STATUS', label: 'Situação', type: 'STATUS' },
  { field: 'HIRED_ON', label: 'Admissão', type: 'DATE' }, { field: 'TERMINATED_ON', label: 'Desligamento', type: 'DATE' },
  { field: 'UNIT', label: 'Unidade', type: 'REFERENCE', kind: 'UNITS' }, { field: 'DEPARTMENT', label: 'Departamento', type: 'REFERENCE', kind: 'DEPARTMENTS' },
  { field: 'POSITION', label: 'Cargo', type: 'REFERENCE', kind: 'POSITIONS' }, { field: 'COST_CENTER', label: 'Centro de custo', type: 'REFERENCE', kind: 'COST_CENTERS' },
  { field: 'WORK_SCHEDULE', label: 'Jornada ou turno', type: 'TEXT' }, { field: 'SALARY', label: 'Salário', type: 'MONEY', sensitive: true },
  ...([
    ['Contato', [['PHONE', 'Telefone', 'TEXT'], ['BIRTH_DATE', 'Nascimento', 'DATE', true], ['EMERGENCY_CONTACT', 'Contato de emergência', 'TEXT', true], ['MANAGER', 'Gestor direto', 'TEXT']]],
    ['Prazos', [['TRIAL_FIRST_ENDS_ON', 'Fim do 1º período de experiência', 'DATE'], ['TRIAL_ENDS_ON', 'Fim da experiência', 'DATE'], ['VACATION_LIMIT', 'Limite para tirar férias', 'DATE'], ['VACATION_STARTS_ON', 'Início das férias marcadas', 'DATE'],
      ['MEDICAL_EXAM_DUE', 'Vencimento do exame periódico', 'DATE'], ['LEAVE_ENDS_ON', 'Retorno previsto do afastamento', 'DATE'], ['TERMINATION_REASON', 'Motivo do desligamento', 'TEXT']]],
    ['Benefícios', [['TRANSPORT_VOUCHER', 'Vale-transporte', 'TEXT'], ['MEAL_VOUCHER', 'Vale-refeição ou alimentação', 'TEXT'], ['HEALTH_PLAN', 'Plano de saúde', 'TEXT']]],
  ] as [string, [string, string, FieldType, boolean?][]][]).flatMap(([group, list]) => list.map(([field, label, type, sensitive]) => ({ field, label, type, sensitive, group }))),
]
/** Lotação: muda a partir de uma data, para o histórico por departamento ficar certo. */
export const PLACEMENT = ['UNIT', 'DEPARTMENT', 'POSITION', 'COST_CENTER']

/** Controle adequado ao tipo do campo. Usado no cadastro e na edição de um único campo. */
export function ValueInput({ field, ...rest }: { field: string } & React.InputHTMLAttributes<HTMLInputElement> & React.SelectHTMLAttributes<HTMLSelectElement>) {
  const structure = useStructure()
  const spec = FIELDS.find((f) => f.field === field)!
  if (spec.type === 'STATUS') return <Select label={spec.label} options={Object.entries(STATUS_INPUT)} {...rest} />
  if (spec.kind) return <Select label={spec.label} empty="Não informado" options={structure.data?.[spec.kind].filter((i) => i.active || i.id === rest.value || i.id === rest.defaultValue).map((i) => [i.id, i.name]) ?? []} {...rest} />
  return <Input label={spec.label} type={spec.type === 'DATE' ? 'date' : spec.type === 'EMAIL' ? 'email' : 'text'} inputMode={spec.type === 'MONEY' ? 'decimal' : spec.type === 'CPF' ? 'numeric' : undefined}
    placeholder={spec.type === 'MONEY' ? '0,00' : undefined} autoComplete="off" list={field === 'TERMINATION_REASON' ? 'motivos' : undefined} {...rest} />
}
/** Motivos de saída mais comuns, para o relatório agrupar. Outros continuam aceitos. */
export const Reasons = () => <datalist id="motivos">{['Pedido de demissão', 'Dispensa sem justa causa', 'Dispensa por justa causa', 'Acordo entre as partes', 'Fim do contrato de experiência', 'Fim de contrato por prazo determinado', 'Aposentadoria', 'Falecimento'].map((m) => <option key={m} value={m} />)}</datalist>

export const toApi = (field: string, value: string) => (FIELDS.find((f) => f.field === field)!.type === 'MONEY' ? parseMoney(value) : value)

export function SourceSelect({ sources, ...rest }: { sources: Source[] } & React.SelectHTMLAttributes<HTMLSelectElement>) {
  return <Select label="Fonte da informação" hint="De qual sistema você está copiando? Se não veio de nenhum, use Cadastro manual." options={sources.filter((s) => s.active).map((s) => [s.id, s.name])} {...rest} />
}

export function NewPerson() {
  const sources = useApi<Source[]>('/sources')
  return (
    <>
      <PageHead title="Cadastrar colaborador" lead="Só o nome é obrigatório. O que faltar pode ser completado depois, por você ou por outra fonte." />
      <Loaded query={sources}>{(list) => <NewPersonForm sources={list} />}</Loaded>
    </>
  )
}

function NewPersonForm({ sources }: { sources: Source[] }) {
  const can = useCan()
  const navigate = useNavigate()
  const form = useForm<Record<string, string>>({ defaultValues: { sourceId: sources.find((s) => s.builtin)?.id, STATUS: 'ACTIVE' } })
  const save = useSave(({ sameName, v: { sourceId, externalId, ...raw } }: { sameName: boolean; v: Record<string, string> }) => api<{ id: string }>('POST', '/people', {
    sourceId, externalId, sameName, values: Object.fromEntries(Object.entries(raw).filter(([, v]) => v).map(([k, v]) => [k, toApi(k, v)])),
  }), 'Colaborador cadastrado.', ({ id }) => navigate('/pessoas/' + id))
  const fields = FIELDS.filter((f) => !f.sensitive || can('PEOPLE_SENSITIVE'))
  const typed = form.formState.isDirty && !save.isSuccess
  useEffect(() => {
    if (!typed) return
    const ask = (e: BeforeUnloadEvent) => e.preventDefault()
    addEventListener('beforeunload', ask)
    return () => removeEventListener('beforeunload', ask)
  }, [typed])
  return (
    <form className="panel" onSubmit={form.handleSubmit((v) => save.mutate({ sameName: false, v }))}>
      <div className="grid">
        <SourceSelect sources={sources} {...form.register('sourceId')} />
        <Input label="Matrícula nesta fonte" hint="Liga este cadastro ao registro do sistema de origem." autoComplete="off" {...form.register('externalId')} />
      </div>
      <hr />
      <div className="grid">
        {fields.filter((f) => !f.group).map((f) => <ValueInput key={f.field} field={f.field} required={f.field === 'FULL_NAME'} {...form.register(f.field)} />)}
      </div>
      {['Contato', 'Prazos', 'Benefícios'].map((g) => (
        <details key={g} className="more"><summary>{g}</summary><div className="grid">{fields.filter((f) => f.group === g).map((f) => <ValueInput key={f.field} field={f.field} {...form.register(f.field)} />)}</div></details>
      ))}
      <ErrorNote error={save.error} />
      <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Cadastrar</Button>
        {save.error instanceof ApiError && save.error.status === 409 && save.error.message.includes('confirme') && <Button onClick={form.handleSubmit((v) => save.mutate({ sameName: true, v }))}>É outra pessoa, cadastrar mesmo assim</Button>}<Link className="btn btn-quiet" to="/pessoas" onClick={(e) => { if (typed && !confirm('Descartar o que foi digitado?')) e.preventDefault() }}>Cancelar</Link></div>
      <Reasons />
    </form>
  )
}

/** Procura um colaborador pelo nome ou matrícula. */
export function PersonPicker({ label = 'Colaborador', hint, value, onChange }: { label?: string; hint?: string; value?: { id: string; name: string }; onChange: (p?: { id: string; name: string }) => void }) {
  const [search, setSearch] = useState('')
  const found = useApi<{ items: Row[] }>('/people?q=' + encodeURIComponent(search), search.length > 1 && !value)
  if (value) return <p className="note">{label}: {value.name} <Button kind="quiet" onClick={() => onChange(undefined)}>Trocar</Button></p>
  return (
    <div className="picker">
      <Input label={label} type="search" placeholder="Busque pelo nome ou matrícula" hint={hint} value={search} onChange={(e) => setSearch(e.target.value)} />
      {search.length > 1 && found.data && (
        <ul className="choices">
          {found.data.items.slice(0, 6).map((p) => <li key={p.id}><Button kind="quiet" onClick={() => onChange({ id: p.id, name: p.fullName })}>{p.fullName}<small>{[p.department, STATUS[p.status]].filter(Boolean).join(', ')}</small></Button></li>)}
          {found.data.items.length === 0 && <li>Ninguém encontrado.</li>}
        </ul>
      )}
    </div>
  )
}

export interface Due { id: string; fullName: string; department: string | null; field: string; label: string; date: string; calculated: boolean }

export function Deadlines() {
  const [params, setParams] = useAddress()
  const structure = useStructure()
  const set = (name: string, value: string) => setParams((p) => { if (value) p.set(name, value); else p.delete(name); return p }, { replace: true })
  const days = params.get('days') ?? '60', only = params.get('campo') ?? ''
  const query = useApi<Due[]>('/people/due?' + new URLSearchParams({ days, ...(params.get('department') ? { department: params.get('department')! } : {}), ...(params.get('unit') ? { unit: params.get('unit')! } : {}) }))
  const options = (kind: StructureKind): [string, string][] => structure.data?.[kind].map((i) => [i.id, i.name]) ?? []
  return (
    <>
      <PageHead title="Vencimentos" lead="Datas do cadastro de quem está no quadro: experiência, férias, exames e retornos." />
      <div className="filters">
        <Select label="Até" options={[['15', 'Próximos 15 dias'], ['30', 'Próximos 30 dias'], ['60', 'Próximos 60 dias'], ['90', 'Próximos 90 dias'], ['365', 'Próximos 12 meses']]} value={days} onChange={(e) => set('days', e.target.value)} />
        <Select label="Assunto" empty="Todos" options={FIELDS.filter((f) => f.group === 'Prazos' && f.type === 'DATE').map((f) => [f.field, f.label])} value={only} onChange={(e) => set('campo', e.target.value)} />
        <Select label="Departamento" empty="Todos" options={options('DEPARTMENTS')} value={params.get('department') ?? ''} onChange={(e) => set('department', e.target.value)} />
        <Select label="Unidade" empty="Todas" options={options('UNITS')} value={params.get('unit') ?? ''} onChange={(e) => set('unit', e.target.value)} />
      </div>
      <Loaded query={query}>
        {(all) => {
          const list = all.filter((d) => !only || d.field === only)
          return list.length === 0 ? <Empty title="Nada vence nesse período"><p>As datas vêm do cadastro, das planilhas importadas ou do cálculo pela admissão.</p></Empty> : (
            <div className="table-wrap"><table>
              <thead><tr><th>Data</th><th>Assunto</th><th>Colaborador</th><th>Departamento</th></tr></thead>
              <tbody>{list.map((d) => <tr key={d.id + d.field}><td className={d.date < today() ? 'late nowrap' : 'nowrap'}>{formatDate(d.date)}{d.date < today() && <small className="late">Vencido</small>}</td><td>{d.label}{d.calculated && <small>Calculado pela admissão{d.field === 'VACATION_LIMIT' && ' e pelas férias registradas'}</small>}</td><td><Link to={'/pessoas/' + d.id}><b>{d.fullName}</b></Link></td><td>{d.department ?? '—'}</td></tr>)}</tbody>
            </table></div>
          )
        }}
      </Loaded>
    </>
  )
}
