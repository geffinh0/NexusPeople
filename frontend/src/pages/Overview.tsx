import { useMemo, useState, type CSSProperties, type ReactNode } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useSearchParams } from 'react-router'
import { api, useApi, useCan, useSave, useSession, useStructure, type Source } from '../api'
import { BarList, ChartCard, TimeChart } from '../charts'
import { ago, formatDate, METHOD, plural, today } from '../format'
import { Count } from '../motion'
import { Button, Dialog, ErrorNote, Input, Loaded, PageHead, Select, SourceTag } from '../ui'
import type { Due } from './People'
import { MyWork } from './Tasks'

interface Counts { active: number; onLeave: number; terminated: number; upcoming: number; conflicts: number; incomplete: number }
interface Movement { first: string; last: string; opening: number; closing: number; hires: number; terminations: number; turnover: number | null; terminationRate: number | null }
interface Group extends Omit<Movement, 'first' | 'last'> { id: string | null; name: string | null }
interface Analytics { total: Movement; months: Movement[]; groups: Record<'UNIT' | 'DEPARTMENT' | 'POSITION', Group[]>; undated: number }
interface Payroll { total: number | null; people: number; withoutSalary: number; departments: { id: string | null; name: string | null; people: number; total: number }[]; hidden: 'SMALL' | 'UNIT' | null }
interface Definition { widgets: string[]; period: string; from?: string; to?: string; department?: string; unit?: string }
export interface View<D> { id: string; name: string; shared: boolean; mine: boolean; owner: string | null; definition: D }

const HIRE = 'var(--serie-1)', LEAVE = 'var(--serie-2)'
const PERIODS: [string, string][] = [['12', 'Últimos 12 meses'], ['24', 'Últimos 24 meses'], ['year', 'Este ano'], ['last-year', 'Ano passado'], ['custom', 'Escolher meses']]
const DEFAULT: Definition = { widgets: ['people', 'work', 'attention', 'movement', 'headcount', 'byDepartment', 'turnover', 'sources'], period: '12' }

const percent = (v: number) => v.toLocaleString('pt-BR', { maximumFractionDigits: 1 }) + '%'
const reais = (v: number) => v.toLocaleString('pt-BR', { style: 'currency', currency: 'BRL', maximumFractionDigits: 0 })
const monthLabel = (iso: string) => new Date(iso + 'T12:00').toLocaleDateString('pt-BR', { month: 'short', year: '2-digit' }).replace('. de ', '/').replace(' de ', '/')

function range(d: Definition): [string, string] {
  const now = new Date(), y = now.getFullYear(), m = now.getMonth()
  const key = (year: number, month: number) => { const t = new Date(year, month, 1); return `${t.getFullYear()}-${String(t.getMonth() + 1).padStart(2, '0')}` }
  if (d.period === 'year') return [key(y, 0), key(y, m)]
  if (d.period === 'last-year') return [key(y - 1, 0), key(y - 1, 11)]
  if (d.period === 'custom' && d.from && d.to) return [d.from, d.to]
  return [key(y, m - (d.period === '24' ? 23 : 11)), key(y, m)]
}

interface Context { definition: Definition; analytics: Analytics; people: (filter: Record<string, string>) => string }
interface Widget { title: string; wide?: boolean; allowed?: (can: ReturnType<typeof useCan>) => boolean; render: (c: Context) => ReactNode }

const groupBars = (c: Context, dimension: keyof Analytics['groups'], param: string, title: string) => (
  <ChartCard title={title} note={`Quadro em ${formatDate(c.analytics.total.last)}`} table={{ head: ['Nome', 'Colaboradores', 'Admissões', 'Desligamentos', 'Rotatividade'], rows: c.analytics.groups[dimension].map((g) => [g.name ?? 'Não informado', g.closing, g.hires, g.terminations, g.turnover === null ? '—' : percent(g.turnover)]) }}>
    <BarList items={c.analytics.groups[dimension].filter((g) => g.closing > 0).map((g) => ({ id: g.id ?? '-', name: g.name ?? 'Não informado', value: g.closing, to: g.id ? c.people({ [param]: g.id, onDate: c.analytics.total.last }) : undefined }))} />
  </ChartCard>
)

const WIDGETS: Record<string, Widget> = {
  people: { title: 'Números do quadro', wide: true, render: (c) => <Canopy {...c} /> },
  work: { title: 'Meu trabalho', wide: true, allowed: (can) => can('TASKS_USE'), render: () => <MyWork /> },
  attention: { title: 'Precisa de atenção', wide: true, render: (c) => <Attention {...c} /> },
  movement: {
    title: 'Admissões e desligamentos',
    render: ({ analytics: { months, total }, people }) => (
      <ChartCard title="Admissões e desligamentos" note={`${plural(total.hires, 'admissão', 'admissões')} e ${plural(total.terminations, 'desligamento', 'desligamentos')} no período`}
        table={{ head: ['Mês', 'Admissões', 'Desligamentos'], rows: months.map((m) => [monthLabel(m.first), m.hires, m.terminations]) }}>
        <TimeChart kind="columns" labels={months.map((m) => monthLabel(m.first))} series={[
          { label: 'Admissões', color: HIRE, values: months.map((m) => m.hires), to: (i) => people({ hiredFrom: months[i]!.first, hiredTo: months[i]!.last }) },
          { label: 'Desligamentos', color: LEAVE, values: months.map((m) => m.terminations), to: (i) => people({ terminatedFrom: months[i]!.first, terminatedTo: months[i]!.last }) }]} />
      </ChartCard>
    ),
  },
  headcount: {
    title: 'Evolução do quadro',
    render: ({ analytics: { months, total }, people }) => (
      <ChartCard title="Evolução do quadro" note={total.closing === total.opening ? 'Mesmo tamanho do início do período' : `${plural(Math.abs(total.closing - total.opening), 'pessoa', 'pessoas')} a ${total.closing > total.opening ? 'mais' : 'menos'} que no início do período`}
        table={{ head: ['Mês', 'Colaboradores no fim do mês'], rows: months.map((m) => [monthLabel(m.first), m.closing]) }}>
        <TimeChart kind="line" labels={months.map((m) => monthLabel(m.first))} series={[{ label: 'Colaboradores', color: HIRE, values: months.map((m) => m.closing), to: (i) => people({ onDate: months[i]!.last }) }]} />
      </ChartCard>
    ),
  },
  turnover: {
    title: 'Rotatividade mensal',
    render: ({ analytics: { months, total } }) => (
      <ChartCard title="Rotatividade mensal" note={<>{total.turnover === null ? 'Sem quadro no período' : `${percent(total.turnover)} no período inteiro`}. <span title="Média entre admissões e desligamentos, dividida pela média entre o quadro no início e no fim do período.">Média de admissões e desligamentos ÷ quadro médio.</span>{total.terminationRate !== null && <> Só desligamentos: {percent(total.terminationRate)}.</>}</>}
        table={{ head: ['Mês', 'Rotatividade'], rows: months.map((m) => [monthLabel(m.first), m.turnover === null ? '—' : percent(m.turnover)]) }}>
        <TimeChart kind="line" whole={false} format={percent} labels={months.map((m) => monthLabel(m.first))} series={[{ label: 'Rotatividade', color: HIRE, values: months.map((m) => m.turnover) }]} />
      </ChartCard>
    ),
  },
  turnoverByDepartment: {
    title: 'Rotatividade por departamento',
    render: ({ analytics, people }) => {
      const rows = analytics.groups.DEPARTMENT.filter((g) => g.turnover !== null).sort((a, b) => b.turnover! - a.turnover!)
      return (
        <ChartCard title="Rotatividade por departamento" note="No período inteiro. Grupos pequenos variam muito com uma única saída." table={{ head: ['Departamento', 'Rotatividade', 'Admissões', 'Desligamentos'], rows: rows.map((g) => [g.name ?? 'Não informado', percent(g.turnover!), g.hires, g.terminations]) }}>
          <BarList format={percent} items={rows.map((g) => ({ id: g.id ?? '-', name: g.name ?? 'Não informado', value: g.turnover!, hint: `${g.hires} admissões, ${g.terminations} desligamentos`, to: g.id ? people({ department: g.id, terminatedFrom: analytics.total.first, terminatedTo: analytics.total.last }) : undefined }))} />
        </ChartCard>
      )
    },
  },
  byDepartment: { title: 'Quadro por departamento', render: (c) => groupBars(c, 'DEPARTMENT', 'department', 'Quadro por departamento') },
  byUnit: { title: 'Quadro por unidade', render: (c) => groupBars(c, 'UNIT', 'unit', 'Quadro por unidade') },
  byPosition: { title: 'Quadro por cargo', render: (c) => groupBars(c, 'POSITION', 'position', 'Quadro por cargo') },
  payroll: { title: 'Salários por departamento', allowed: (can) => can('PAYROLL_TOTALS'), render: ({ definition }) => <PayrollCard definition={definition} /> },
  sources: { title: 'De onde vêm os dados', wide: true, allowed: (can) => can('SOURCES_VIEW'), render: () => <Feeds /> },
}

const query = (values: Record<string, string | undefined>) => new URLSearchParams(Object.entries(values).filter(([, v]) => v) as [string, string][]).toString()

export function Overview() {
  const can = useCan()
  const { data: session } = useSession()
  const structure = useStructure()
  const [params, setParams] = useSearchParams()
  const views = useApi<View<Definition>[]>('/views?kind=DASHBOARD')
  const counts = useApi<Counts>('/overview')
  const [draft, setDraft] = useState<Definition | null>(null)
  const [editing, setEditing] = useState(false)
  const [saving, setSaving] = useState<'new' | 'edit' | null>(null)
  const current = views.data?.find((v) => v.id === params.get('painel'))
  const definition = draft ?? current?.definition ?? DEFAULT
  const [from, to] = range(definition)
  const analytics = useApi<Analytics>('/analytics?' + query({ from, to, department: definition.department, unit: definition.unit }), from <= to)
  const change = (part: Partial<Definition>) => setDraft({ ...definition, ...part })
  const remove = useSave(() => api('DELETE', '/views/' + current!.id), 'Painel excluído.', () => { setParams({}); setDraft(null); setEditing(false) })
  const options = (kind: 'UNITS' | 'DEPARTMENTS'): [string, string][] => structure.data?.[kind].map((i) => [i.id, i.name]) ?? []
  const people = (filter: Record<string, string>) => '/pessoas?' + query({ department: definition.department, unit: definition.unit, ...filter })
  const empty = counts.data && counts.data.active + counts.data.onLeave + counts.data.terminated + counts.data.upcoming === 0 && !session?.scoped

  if (empty) return <><PageHead title="Visão geral" /><Headline definition={DEFAULT} people={people} /><FirstSteps /></>
  const widgets = definition.widgets.filter((w) => WIDGETS[w] && (WIDGETS[w].allowed?.(can) ?? true))
  const swap = (i: number, j: number) => { const list = [...widgets]; [list[i], list[j]] = [list[j]!, list[i]!]; change({ widgets: list }) }
  return (
    <>
      <PageHead title={current?.name ?? 'Visão geral'} lead={session?.scoped ? 'Números dos departamentos e unidades a que você tem acesso.' : current && !current.mine ? `Compartilhado por ${current.owner ?? 'outra pessoa'}` : undefined}>
        {views.data && views.data.length > 0 && (
          <select aria-label="Painel" value={current?.id ?? ''} onChange={(e) => { setDraft(null); setEditing(false); setParams(e.target.value ? { painel: e.target.value } : {}) }}>
            <option value="">Visão geral</option>{views.data.map((v) => <option key={v.id} value={v.id}>{v.name}</option>)}
          </select>
        )}
        {draft && <Button kind="primary" onClick={() => setSaving(current?.mine ? 'edit' : 'new')}>{current?.mine ? 'Salvar painel' : 'Salvar como painel'}</Button>}
        <Button onClick={() => setEditing(!editing)} aria-pressed={editing}>{editing ? 'Concluir edição' : 'Personalizar'}</Button>
      </PageHead>
      <div className="filters">
        <Select label="Período" options={PERIODS} value={definition.period} onChange={(e) => change({ period: e.target.value, ...(e.target.value === 'custom' ? { from, to } : {}) })} />
        {definition.period === 'custom' && <><Input label="De" type="month" value={from} max={to} onChange={(e) => e.target.value && change({ from: e.target.value })} /><Input label="Até" type="month" value={to} min={from} onChange={(e) => e.target.value && change({ to: e.target.value })} /></>}
        <Select label="Departamento" empty="Todos" options={options('DEPARTMENTS')} value={definition.department ?? ''} onChange={(e) => change({ department: e.target.value || undefined })} />
        <Select label="Unidade" empty="Todas" options={options('UNITS')} value={definition.unit ?? ''} onChange={(e) => change({ unit: e.target.value || undefined })} />
        {editing && Object.entries(WIDGETS).some(([k, w]) => !widgets.includes(k) && (w.allowed?.(can) ?? true)) && (
          <Select label="Adicionar indicador" empty="Escolha…" value="" options={Object.entries(WIDGETS).filter(([k, w]) => !widgets.includes(k) && (w.allowed?.(can) ?? true)).map(([k, w]) => [k, w.title])} onChange={(e) => change({ widgets: [...widgets, e.target.value] })} />
        )}
        {draft && <Button kind="quiet" onClick={() => setDraft(null)}>Desfazer mudanças</Button>}
        {editing && current?.mine && <Button kind="danger" busy={remove.isPending} onClick={() => confirm(`Excluir o painel “${current.name}”?`) && remove.mutate(undefined)}>Excluir painel</Button>}
      </div>
      <ErrorNote error={remove.error} />
      <Loaded query={analytics}>
        {(a) => (
          <>
            {a.undated > 0 && <p className="note note-warn">{plural(a.undated, 'pessoa não entra', 'pessoas não entram')} nos gráficos por falta da data de admissão ou de desligamento. <Link to={people({ undated: 'true' })}>Ver quem são</Link></p>}
            <div className="dashboard">
              {widgets.map((w, i) => (
                <div key={w} className={WIDGETS[w]!.wide ? 'wide' : ''}>
                  {editing && <div className="widget-tools"><b>{WIDGETS[w]!.title}</b>
                    <Button aria-label={`Mover ${WIDGETS[w]!.title} para antes`} disabled={i === 0} onClick={() => swap(i, i - 1)}>←</Button>
                    <Button aria-label={`Mover ${WIDGETS[w]!.title} para depois`} disabled={i === widgets.length - 1} onClick={() => swap(i, i + 1)}>→</Button>
                    <Button onClick={() => change({ widgets: widgets.filter((x) => x !== w) })}>Remover</Button></div>}
                  {WIDGETS[w]!.render({ definition, analytics: a, people })}
                </div>
              ))}
            </div>
          </>
        )}
      </Loaded>
      {saving && <SaveView kind="DASHBOARD" title={saving === 'edit' ? 'Salvar painel' : 'Novo painel'} view={saving === 'edit' ? current : undefined} definition={definition} onClose={() => setSaving(null)} onSaved={(id) => { setDraft(null); setEditing(false); setSaving(null); setParams({ painel: id }) }} />}
    </>
  )
}

export function SaveView<D>({ kind, title, view, definition, onClose, onSaved }: { kind: 'DASHBOARD' | 'REPORT'; title: string; view?: View<D>; definition: D; onClose: () => void; onSaved: (id: string) => void }) {
  const can = useCan()
  const form = useForm({ defaultValues: { name: view?.name ?? '', shared: view?.shared ?? false } })
  const save = useSave(async (v: { name: string; shared: boolean }) => {
    const body = { ...v, definition }
    return view ? (await api('PUT', '/views/' + view.id, body), view.id) : (await api<{ id: string }>('POST', '/views?kind=' + kind, body)).id
  }, 'Salvo.', onSaved)
  return (
    <Dialog title={title} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Input label="Nome" required maxLength={120} autoFocus {...form.register('name')} />
        {can('VIEWS_SHARE') && <label className="toggle"><input type="checkbox" {...form.register('shared')} />Compartilhar com a empresa. Cada pessoa vê só os dados que já pode ver.</label>}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

const WIDTH = 640
/** Um ramo com `count` folhas, alternadas dos dois lados; as primeiras `fresh` saem à parte, em outra cor. */
function leaves(from: number, to: number, step: number) {
  let d = ''
  for (let i = from; i < to; i++) {
    const x = 6 + (i + .5) * step, side = i % 2 ? 1 : -1, l = Math.min(15, step * 2.1), tipX = x + l * .72, tipY = 17 + side * l * .78, w = l * .3
    d += `M${x.toFixed(1)} 17Q${(x + l * .12 - w * .2).toFixed(1)} ${(17 + side * (l * .4 + w * .6)).toFixed(1)} ${tipX.toFixed(1)} ${tipY.toFixed(1)}Q${(x + l * .62 + w * .5).toFixed(1)} ${(17 + side * l * .18).toFixed(1)} ${x.toFixed(1)} 17Z`
  }
  return d
}

/** O quadro como ramos: um por departamento, com uma folha para cada pessoa. */
function Canopy(c: Context) {
  const groups = c.analytics.groups.DEPARTMENT.filter((g) => g.closing > 0), key = JSON.stringify(groups)
  // Com muitos departamentos, os menores formam um ramo só.
  const branches = useMemo(() => {
    const shown = groups.slice(0, groups.length > 12 ? 11 : 12), rest = groups.slice(shown.length)
    return [...shown.map((g) => ({ id: g.id ?? '-', name: g.name ?? 'Não informado', people: g.closing, hires: g.hires })), ...(rest.length ? [{ id: '+', name: `Outros ${rest.length}`, people: rest.reduce((s, g) => s + g.closing, 0), hires: rest.reduce((s, g) => s + g.hires, 0) }] : [])]
  }, [key])
  const most = Math.max(1, ...branches.map((b) => b.people)), unit = Math.ceil(most / 90), step = Math.min(15, (WIDTH - 24) / Math.ceil(most / unit))
  const to = (id: string) => c.people({ ...(id === '-' || id === '+' ? {} : { department: id }), onDate: c.analytics.total.last })
  return (
    <div className="canopy">
      <Headline {...c} />
      {branches.length > 0 && <div>
        <ul className="branches">
          {branches.map((b, i) => {
            const total = Math.ceil(b.people / unit), fresh = Math.min(total, Math.round(b.hires / unit))
            return (
              <li key={b.id} style={{ '--i': i } as CSSProperties}><Link to={to(b.id)}>
                <span>{b.name}</span>
                <svg viewBox={`0 0 ${WIDTH} 34`} aria-hidden="true"><path className="stem" d={`M0 17H${(6 + total * step + 4).toFixed(1)}`} /><path d={leaves(0, total - fresh, step)} /><path className="fresh" d={leaves(total - fresh, total, step)} /></svg>
                <strong>{b.people.toLocaleString('pt-BR')}</strong>
              </Link></li>
            )
          })}
        </ul>
        <p className="caption">Cada folha é {unit === 1 ? 'uma pessoa' : `um grupo de ${unit} pessoas`}. <span className="nowrap"><i />Admissões no período.</span></p>
      </div>}
    </div>
  )
}

type Scope = Pick<Context, 'definition' | 'people'>
const useCounts = (d: Definition) => useApi<Counts>('/overview?' + query({ department: d.department, unit: d.unit }))

function Headline({ definition, people }: Scope) {
  return (
    <Loaded query={useCounts(definition)}>
      {(c) => (
        <section aria-label="Quadro de pessoal hoje" className="headline">
          <Link to={people({ status: 'ACTIVE' })} className="headline-main"><b><Count value={c.active} /></b><span>{c.active === 1 ? 'colaborador ativo' : 'colaboradores ativos'}</span></Link>
          <Link to={people({ status: 'ON_LEAVE' })}><b><Count value={c.onLeave} /></b><span>{c.onLeave === 1 ? 'afastado' : 'afastados'}</span></Link>
          {c.upcoming > 0 && <Link to={people({ status: 'UPCOMING' })}><b><Count value={c.upcoming} /></b><span>{c.upcoming === 1 ? 'admissão prevista' : 'admissões previstas'}</span></Link>}
          <Link to={people({ status: 'TERMINATED' })}><b><Count value={c.terminated} /></b><span>{c.terminated === 1 ? 'desligado' : 'desligados'}</span></Link>
        </section>
      )}
    </Loaded>
  )
}

function Attention({ definition, people }: Scope) {
  const can = useCan()
  const place = query({ department: definition.department, unit: definition.unit })
  const sources = useApi<Source[]>('/sources', can('SOURCES_VIEW'))
  const imports = useApi<{ id: string; fileName: string; sourceId: string; status: string; mine: boolean; failed: number; pending: number }[]>('/imports', can('IMPORTS_RUN'))
  const due = useApi<Due[]>('/people/due?' + query({ days: '30', department: definition.department, unit: definition.unit }))
  const documents = useApi<{ expired: number; expiring: number; missing: number }>('/documents/summary?' + place, can('DOCUMENTS_VIEW')).data ?? { expired: 0, expiring: 0, missing: 0 }
  const stale = sources.data?.filter((s) => s.active && s.stale) ?? []
  const late = due.data?.filter((d) => d.date < today()).length ?? 0
  // Só o arquivo mais recente de cada fonte: o anterior já foi substituído.
  const latest = imports.data?.filter((r) => r.status === 'DONE').filter((r, i, all) => all.findIndex((x) => x.sourceId === r.sourceId) === i && r.failed + r.pending > 0) ?? []
  const drafts = imports.data?.filter((r) => r.status === 'DRAFT' && r.mine) ?? []
  return (
    <section>
      <h2>Precisa de atenção</h2>
      <Loaded query={useCounts(definition)}>
        {(c) => c.conflicts + c.incomplete + stale.length + latest.length + drafts.length + (due.data?.length ?? 0) + documents.expired + documents.expiring + documents.missing === 0 ? <p className="calm">Nenhuma divergência, vencimento próximo, cadastro incompleto ou fonte desatualizada.</p> : (
          <ul className="attention spread">
            {c.conflicts > 0 && <li><Link to={people({ conflicts: 'true' })}><b>{plural(c.conflicts, 'colaborador com divergência', 'colaboradores com divergência')}</b><span>As fontes informam valores diferentes e falta decidir qual vale.</span></Link></li>}
            {c.incomplete > 0 && <li><Link to={people({ incomplete: 'true' })}><b>{plural(c.incomplete, 'cadastro incompleto', 'cadastros incompletos')}</b><span>Falta CPF, admissão, unidade, departamento ou cargo.</span></Link></li>}
            {!!due.data?.length && <li><Link to={'/pessoas/vencimentos?' + query({ days: '30', department: definition.department, unit: definition.unit })}><b>{plural(due.data.length, 'vencimento', 'vencimentos')} até daqui a 30 dias</b><span>Experiência, férias, exames e retornos.{late > 0 && ` ${late === 1 ? 'Um já passou' : `${late} já passaram`} da data.`}</span></Link></li>}
            {documents.expired > 0 && <li><Link to={'/documentos?state=expired&' + place}><b>{plural(documents.expired, 'documento vencido', 'documentos vencidos')}</b><span>De quem está no quadro. Anexe a versão nova.</span></Link></li>}
            {documents.expiring > 0 && <li><Link to={'/documentos?state=expiring&' + place}><b>{plural(documents.expiring, 'documento vence', 'documentos vencem')} em 30 dias</b></Link></li>}
            {documents.missing > 0 && <li><Link to={'/documentos/faltam?' + place}><b>{plural(documents.missing, 'documento obrigatório falta', 'documentos obrigatórios faltam')}</b><span>Veja de quem e anexe.</span></Link></li>}
            {drafts.map((r) => <li key={r.id}><Link to={'/integracoes/importacoes/' + r.id}><b>A importação de {r.fileName} não foi concluída</b><span>O arquivo foi enviado, mas nada foi gravado ainda.</span></Link></li>)}
            {latest.map((r) => <li key={r.id}><Link to={'/integracoes/importacoes/' + r.id}><b>{plural(r.failed + r.pending, 'linha ficou', 'linhas ficaram')} de fora em {r.fileName}</b><span>Veja os motivos e envie o arquivo corrigido.</span></Link></li>)}
            {stale.map((s) => <li key={s.id}><Link to="/integracoes"><b>{s.name} está desatualizada</b><span>Último recebimento {ago(s.lastReceivedAt!)}; o esperado é a cada {plural(s.freshnessDays!, 'dia', 'dias')}.</span></Link></li>)}
          </ul>
        )}
      </Loaded>
    </section>
  )
}

function PayrollCard({ definition }: { definition: Definition }) {
  return (
    <Loaded query={useApi<Payroll>('/analytics/payroll?' + query({ department: definition.department, unit: definition.unit }))}>
      {(p) => (
        <ChartCard title="Salários por departamento" note={<>{p.total === null ? (p.hidden === 'UNIT' ? 'O custo é por departamento. Tire o filtro de unidade para ver.' : 'Não aparece para menos de 3 pessoas com salário, nem quando daria para descobrir o de alguém comparando os departamentos.') : <>{reais(p.total)} por mês, {plural(p.people, 'pessoa', 'pessoas')}.</>} Soma dos salários-base de quem está no quadro hoje, sem encargos.{p.withoutSalary > 0 && ` ${plural(p.withoutSalary, 'pessoa está', 'pessoas estão')} sem salário informado.`}</>}
          table={{ head: ['Departamento', 'Pessoas', 'Total'], rows: p.departments.map((d) => [d.name ?? 'Não informado', d.people, reais(d.total)]) }}>
          <BarList format={reais} items={p.departments.map((d) => ({ id: d.id ?? '-', name: d.name ?? 'Não informado', value: d.total, to: d.id ? '/pessoas?department=' + d.id : undefined }))} />
        </ChartCard>
      )}
    </Loaded>
  )
}

function Feeds() {
  return (
    <section>
      <h2>De onde vêm os dados</h2>
      <Loaded query={useApi<Source[]>('/sources')}>
        {(list) => (
          <ul className="feeds">
            {list.filter((s) => s.active).map((s) => (
              <li key={s.id}>
                <SourceTag id={s.id} name={s.name} />
                <span>{METHOD[s.method]}</span>
                <span><Link to={'/pessoas?source=' + s.id}>{plural(s.people, 'colaborador', 'colaboradores')}</Link></span>
                <span className={s.stale ? 'late' : ''}>{s.lastReceivedAt ? `Recebido ${ago(s.lastReceivedAt)}` : 'Nada recebido ainda'}</span>
              </li>
            ))}
          </ul>
        )}
      </Loaded>
    </section>
  )
}

function FirstSteps() {
  const can = useCan()
  const { data } = useStructure()
  const { data: sources } = useApi<Source[]>('/sources', can('SOURCES_VIEW'))
  const steps: [boolean, boolean, string, string, string][] = [
    [can('ORG_MANAGE'), !!data && data.DEPARTMENTS.length > 0, '/administracao/estrutura', 'Cadastre a estrutura', 'Unidades, departamentos, cargos e centros de custo.'],
    [can('SOURCES_MANAGE'), !!sources?.some((s) => !s.builtin), '/integracoes', 'Registre os sistemas que a empresa já usa', 'Folha, ponto, benefícios: cada um é uma fonte de dados.'],
    [can('SOURCES_MANAGE'), false, '/integracoes/oficiais', 'Diga qual fonte manda em cada campo', 'Quando dois sistemas discordarem, a fonte oficial prevalece.'],
    [can('IMPORTS_RUN'), false, '/integracoes/importacoes', 'Importe a primeira planilha', 'Uma exportação da folha é o melhor começo.'],
  ]
  return (
    <section>
      <h2>Para começar</h2>
      <ol className="steps">
        {steps.filter(([allowed]) => allowed).map(([, done, to, title, text]) => (
          <li key={to} className={done ? 'done' : ''}><Link to={to}><b>{title}</b><span>{done ? 'Feito' : text}</span></Link></li>
        ))}
      </ol>
    </section>
  )
}
