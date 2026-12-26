import { useState } from 'react'
import { Link } from 'react-router'
import { api, useApi, useCan, useSave, useStructure, type StructureKind } from '../api'
import { formatDate, formatValue, plural, today } from '../format'
import { useAddress } from '../params'
import { Button, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, Status } from '../ui'

interface Period { number: number; startsOn: string; endsOn: string; limitOn: string | null; entitled: number; used: number; lost: boolean; settled: boolean }
interface Vacation { id: string; number: number; startsOn: string; endsOn: string; days: number; soldDays: number }
interface Leave { id: string; startsOn: string; expectedReturn: string | null; returnedOn: string | null }
interface Absences { periods: Period[]; vacations: Vacation[]; leaves: Leave[] }
type Saved = { warnings: string[] }

const KIND = { SICKNESS: 'Doença', ACCIDENT: 'Acidente de trabalho', MATERNITY: 'Maternidade ou adoção', PATERNITY: 'Paternidade', MILITARY: 'Serviço militar', UNPAID: 'Licença sem remuneração', OTHER: 'Outro' }
const days = (n: number) => plural(n, 'dia', 'dias')
const later = (day: string, n: number) => { const d = new Date(day + 'T12:00:00Z'); d.setUTCDate(d.getUTCDate() + n); return d.toISOString().slice(0, 10) }
const open = (p: Period) => !p.lost && !p.settled && p.used < p.entitled

export function AbsencesPanel({ person, canEdit }: { person: { id: string; hiredOn: boolean }; canEdit: boolean }) {
  const can = useCan()
  const query = useApi<Absences>(`/people/${person.id}/absences`)
  const [dialog, setDialog] = useState<'vacation' | 'leave' | { period: Period } | { back: Leave }>()
  const [warnings, setWarnings] = useState<string[]>([])
  const [all, setAll] = useState(false)
  const [reasons, setReasons] = useState<Record<string, string>>()
  const reveal = useSave(() => api<Record<string, string>>('POST', `/people/${person.id}/leaves/sensitive`), undefined, setReasons)
  const remove = useSave((path: string) => api('DELETE', `/people/${person.id}/${path}`), 'Registro retirado.')
  const done = (r: Saved) => { setWarnings(r.warnings); setReasons(undefined); setDialog(undefined) }
  return (
    <section className="panel">
      <h2>Férias e afastamentos</h2>
      {warnings.map((w) => <p key={w} className="note note-warn" role="status">{w}</p>)}
      <ErrorNote error={remove.error ?? reveal.error} />
      <Loaded query={query}>
        {({ periods, vacations, leaves }) => {
          const shown = all ? periods : periods.filter((p, i) => open(p) || i === 0)
          return <>
            {periods.length === 0 && <p className="muted">{person.hiredOn ? 'A contagem das férias começa na admissão.' : 'Informe a admissão para contar os períodos de férias.'}</p>}
            <ul className="history">
              {shown.map((p) => (
                <li key={p.number}>
                  <p><b>{p.number}º período</b> {p.lost ? <Status tone="off">Sem direito</Status> : p.settled ? <Status tone="off">Quitado</Status> : p.used >= p.entitled ? <Status tone="ok">Completo</Status>
                    : p.endsOn >= today() ? <>em aquisição até {formatDate(p.endsOn)}</> : <>faltam {days(p.entitled - p.used)}</>}</p>
                  <small>{formatDate(p.startsOn)} a {formatDate(p.endsOn)}{p.limitOn && p.endsOn < today() && <> · <span className={p.limitOn < today() ? 'late' : ''}>começar até {formatDate(p.limitOn)}</span></>}</small>
                  {canEdit && !p.lost && <Button kind="quiet" aria-label={`Ajustar o ${p.number}º período`} onClick={() => setDialog({ period: p })}>Ajustar</Button>}
                </li>
              ))}
            </ul>
            {periods.length > shown.length || all ? <p><Button kind="quiet" aria-expanded={all} onClick={() => setAll(!all)}>{all ? 'Mostrar só o que está em aberto' : `Mostrar todos os ${periods.length} períodos`}</Button></p> : null}
            {vacations.length > 0 && <><h3>Férias registradas</h3><ul className="history">{vacations.map((v) => (
              <li key={v.id}><p>{formatDate(v.startsOn)} a {formatDate(v.endsOn)}</p><small>{days(v.days)} do {v.number}º período{v.soldDays > 0 && ` · ${days(v.soldDays)} vendidos`}</small>
                {canEdit && <Button kind="quiet" aria-label={`Retirar as férias de ${formatDate(v.startsOn)}`} onClick={() => confirm(`Retirar as férias de ${formatDate(v.startsOn)}?`) && remove.mutate('vacations/' + v.id)}>Retirar</Button>}</li>))}</ul></>}
            {leaves.length > 0 && <><h3>Afastamentos</h3><ul className="history">{leaves.map((l) => (
              <li key={l.id}><p>{l.startsOn > today() ? 'A partir de' : 'Desde'} {formatDate(l.startsOn)}{l.returnedOn && `, voltou em ${formatDate(l.returnedOn)}`}{reasons?.[l.id] && <> · <b>{reasons[l.id]}</b></>}</p>
                {!l.returnedOn && <small className={l.expectedReturn && l.expectedReturn < today() ? 'late' : ''}>{l.expectedReturn ? `Volta prevista em ${formatDate(l.expectedReturn)}` : 'Sem previsão de volta'}</small>}
                {canEdit && <span className="actions">{!l.returnedOn && <Button kind="quiet" onClick={() => setDialog({ back: l })}>{l.startsOn > today() ? 'Mudar a volta' : 'Registrar a volta'}</Button>}
                  <Button kind="quiet" aria-label={`Retirar o afastamento de ${formatDate(l.startsOn)}`} onClick={() => confirm(`Retirar o afastamento de ${formatDate(l.startsOn)}? Use só se ele não aconteceu.`) && remove.mutate('leaves/' + l.id)}>Retirar</Button></span>}</li>))}</ul>
              {can('PEOPLE_SENSITIVE') && !reasons && <p><Button kind="quiet" busy={reveal.isPending} title="A consulta fica registrada na auditoria" onClick={() => reveal.mutate(undefined)}>Mostrar os motivos</Button></p>}</>}
            {canEdit && <div className="actions">{periods.some(open) && <Button onClick={() => setDialog('vacation')}>Registrar férias</Button>}<Button onClick={() => setDialog('leave')}>Registrar afastamento</Button></div>}
            {dialog === 'vacation' && <VacationForm id={person.id} periods={periods.filter(open).reverse()} onClose={() => setDialog(undefined)} onSaved={done} />}
          </>
        }}
      </Loaded>
      {dialog === 'leave' && <LeaveForm id={person.id} onClose={() => setDialog(undefined)} onSaved={done} />}
      {typeof dialog === 'object' && 'period' in dialog && <PeriodForm id={person.id} period={dialog.period} onClose={() => setDialog(undefined)} />}
      {typeof dialog === 'object' && 'back' in dialog && <ReturnForm id={person.id} leave={dialog.back} onClose={() => setDialog(undefined)} onSaved={done} />}
    </section>
  )
}

function VacationForm({ id, periods, onClose, onSaved }: { id: string; periods: Period[]; onClose: () => void; onSaved: (r: Saved) => void }) {
  const first = periods[0]!
  const [v, setV] = useState({ number: String(first.number), startsOn: '', days: String(first.entitled - first.used), soldDays: '0', collective: false })
  const period = periods.find((p) => p.number === Number(v.number))!
  const save = useSave(() => api<Saved>('POST', `/people/${id}/vacations`, { ...v, number: Number(v.number), days: Number(v.days), soldDays: Number(v.soldDays) }), 'Férias registradas.', onSaved)
  return (
    <Dialog title="Registrar férias" onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <Select label="Período aquisitivo" options={periods.map((p) => [String(p.number), `${p.number}º: ${formatDate(p.startsOn)} a ${formatDate(p.endsOn)}, faltam ${days(p.entitled - p.used)}`])} value={v.number}
          onChange={(e) => { const p = periods.find((x) => x.number === Number(e.target.value))!; setV({ ...v, number: e.target.value, days: String(p.entitled - p.used) }) }} />
        <div className="grid"><Input label="Início" type="date" required value={v.startsOn} onChange={(e) => setV({ ...v, startsOn: e.target.value })} />
          <Input label="Dias de descanso" type="number" min={5} max={30} required value={v.days} onChange={(e) => setV({ ...v, days: e.target.value })} />
          <Input label="Dias vendidos" type="number" min={0} max={10} required value={v.soldDays} onChange={(e) => setV({ ...v, soldDays: e.target.value })} /></div>
        {v.startsOn && Number(v.days) > 0 && <p className="field-hint">Volta em {formatDate(later(v.startsOn, Number(v.days)))}.</p>}
        {period.endsOn >= (v.startsOn || today()) && <label className="toggle"><input type="checkbox" checked={v.collective} onChange={(e) => setV({ ...v, collective: e.target.checked })} />São férias coletivas ou antecipadas</label>}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Registrar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

function PeriodForm({ id, period: p, onClose }: { id: string; period: Period; onClose: () => void }) {
  const [v, setV] = useState({ entitled: String(p.entitled), settled: p.settled })
  const save = useSave(() => api('PUT', `/people/${id}/vacation-periods/${p.number}`, { entitled: Number(v.entitled), settled: v.settled }), 'Período ajustado.', onClose)
  return (
    <Dialog title={`${p.number}º período aquisitivo`} onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <p className="muted">{formatDate(p.startsOn)} a {formatDate(p.endsOn)}</p>
        <Input label="Dias de direito" type="number" min={p.used} max={30} required hint="São 30. Faltas sem justificativa reduzem para 24, 18 ou 12." value={v.entitled} onChange={(e) => setV({ ...v, entitled: e.target.value })} />
        <label className="toggle"><input type="checkbox" checked={v.settled} onChange={(e) => setV({ ...v, settled: e.target.checked })} />Este período e os anteriores já foram quitados</label>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

function LeaveForm({ id, onClose, onSaved }: { id: string; onClose: () => void; onSaved: (r: Saved) => void }) {
  const [v, setV] = useState({ kind: '', startsOn: '', expectedReturn: '', returnedOn: '' })
  const [over, setOver] = useState(false)
  const save = useSave(() => api<Saved>('POST', `/people/${id}/leaves`, { kind: v.kind, startsOn: v.startsOn, expectedReturn: over ? null : v.expectedReturn || null, returnedOn: over ? v.returnedOn : null }), 'Afastamento registrado.', onSaved)
  return (
    <Dialog title="Registrar afastamento" onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <Select label="Motivo" required empty="Escolha" hint="Fica reservado a quem vê dados sensíveis. Os demais veem só as datas." options={Object.entries(KIND)} value={v.kind} onChange={(e) => setV({ ...v, kind: e.target.value })} />
        <Input label="Primeiro dia fora" type="date" required value={v.startsOn} onChange={(e) => setV({ ...v, startsOn: e.target.value })} />
        <label className="toggle"><input type="checkbox" checked={over} onChange={(e) => setOver(e.target.checked)} />A pessoa já voltou</label>
        {over ? <Input label="Dia da volta" type="date" required value={v.returnedOn} onChange={(e) => setV({ ...v, returnedOn: e.target.value })} />
          : <Input label="Volta prevista" type="date" hint="Deixe em branco se não há previsão." value={v.expectedReturn} onChange={(e) => setV({ ...v, expectedReturn: e.target.value })} />}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Registrar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

function ReturnForm({ id, leave: l, onClose, onSaved }: { id: string; leave: Leave; onClose: () => void; onSaved: (r: Saved) => void }) {
  const future = l.startsOn > today()
  const [expected, setExpected] = useState(future)
  const [day, setDay] = useState(future ? l.expectedReturn ?? '' : today())
  const save = useSave(() => api<Saved>('POST', `/people/${id}/leaves/${l.id}/return`, { day, expected }), expected ? 'Previsão atualizada.' : 'Volta registrada.', onSaved)
  return (
    <Dialog title={future ? 'Mudar a volta prevista' : 'Volta do afastamento'} onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <Input label={expected ? 'Volta prevista' : 'Dia da volta'} type="date" required value={day} onChange={(e) => setDay(e.target.value)} />
        {!future && <label className="toggle"><input type="checkbox" checked={expected} onChange={(e) => setExpected(e.target.checked)} />Ainda não voltou, só mudou a previsão</label>}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

interface Pay { field: string; label: string; display: string | null; since: string; reason: string | null; source: string; actor: string }

/** Salário e benefícios ao longo do tempo. */
export function PayPanel({ id }: { id: string }) {
  const [rows, setRows] = useState<Pay[]>()
  const show = useSave(() => api<Pay[]>('POST', `/people/${id}/compensation/sensitive`), undefined, setRows)
  const salaries = rows?.filter((r) => r.field === 'SALARY') ?? []
  const change = (r: Pay) => {
    const before = salaries[salaries.indexOf(r) + 1]
    if (r.field !== 'SALARY' || !r.display || !before?.display || Number(before.display) === 0) return null
    const pct = (Number(r.display) / Number(before.display) - 1) * 100
    return Math.abs(pct) < 0.05 ? null : `${pct > 0 ? '+' : '−'}${Math.abs(pct).toLocaleString('pt-BR', { maximumFractionDigits: 1 })}%`
  }
  return (
    <section className="panel">
      <h2>Salário e benefícios</h2>
      <ErrorNote error={show.error} />
      {!rows ? <Button busy={show.isPending} title="A consulta fica registrada na auditoria" onClick={() => show.mutate(undefined)}>Mostrar o histórico</Button> : rows.length === 0 ? <p className="muted">Nada informado ainda.</p> : <>
        <ul className="history">{rows.map((r, i) => (
          <li key={i}><p><b>{r.label}</b> {r.display === null ? 'retirado' : formatValue(r.field === 'SALARY' ? 'MONEY' : 'TEXT', r.display)} {change(r) && <span className="muted">{change(r)}</span>}</p>
            <small>Desde {formatDate(r.since)}{r.reason && ` · ${r.reason}`} · {r.source}</small></li>))}</ul>
        <Button kind="quiet" onClick={() => setRows(undefined)}>Ocultar</Button></>}
    </section>
  )
}

interface Away { employeeId: string; fullName: string; department: string | null; type: 'VACATION' | 'LEAVE'; startsOn: string; returnsOn: string | null; expected: boolean }

/** Quem está ou estará fora: para planejar férias sem deixar a equipe descoberta. */
export function AbsencesPage() {
  const [params, setParams] = useAddress()
  const structure = useStructure()
  const from = params.get('de') || today()
  const span = params.get('por') || '30'
  const set = (name: string, value: string) => setParams((p) => { if (value) p.set(name, value); else p.delete(name); return p }, { replace: true })
  const query = useApi<Away[]>('/absences?' + new URLSearchParams({ from, to: later(from, Number(span)), ...(params.get('department') ? { department: params.get('department')! } : {}), ...(params.get('unit') ? { unit: params.get('unit')! } : {}) }))
  const options = (kind: StructureKind): [string, string][] => structure.data?.[kind].map((i) => [i.id, i.name]) ?? []
  const type = params.get('tipo') ?? ''
  return (
    <>
      <PageHead title="Férias e afastamentos" lead="Quem está ou estará fora. O registro é feito no cadastro de cada pessoa." />
      <div className="filters">
        <Field label="A partir de">{(ids) => <input type="date" value={from} onChange={(e) => e.target.value && set('de', e.target.value)} {...ids} />}</Field>
        <Select label="Durante" options={[['0', 'Só esse dia'], ['30', '30 dias'], ['90', '3 meses'], ['180', '6 meses'], ['365', '12 meses']]} value={span} onChange={(e) => set('por', e.target.value)} />
        <Select label="Tipo" empty="Todos" options={[['VACATION', 'Férias'], ['LEAVE', 'Afastamentos']]} value={type} onChange={(e) => set('tipo', e.target.value)} />
        <Select label="Departamento" empty="Todos" options={options('DEPARTMENTS')} value={params.get('department') ?? ''} onChange={(e) => set('department', e.target.value)} />
        <Select label="Unidade" empty="Todas" options={options('UNITS')} value={params.get('unit') ?? ''} onChange={(e) => set('unit', e.target.value)} />
      </div>
      <Loaded query={query}>
        {(all) => {
          const list = all.filter((a) => !type || a.type === type)
          return list.length === 0 ? <Empty title="Ninguém fora nesse período" /> : (
            <div className="table-wrap"><table>
              <thead><tr><th>Colaborador</th><th>Tipo</th><th>Início</th><th>Volta</th><th>Departamento</th></tr></thead>
              <tbody>{list.map((a, i) => <tr key={i}><td><Link to={'/pessoas/' + a.employeeId}><b>{a.fullName}</b></Link></td><td>{a.type === 'VACATION' ? 'Férias' : 'Afastamento'}</td><td className="nowrap">{formatDate(a.startsOn)}</td>
                <td className="nowrap">{a.returnsOn ? <>{formatDate(a.returnsOn)}{a.expected && <small className={a.returnsOn < today() ? 'late' : ''}>Previsão</small>}</> : 'Sem previsão'}</td><td>{a.department ?? '—'}</td></tr>)}</tbody>
            </table></div>
          )
        }}
      </Loaded>
    </>
  )
}
