import { useState, type CSSProperties, type ReactNode } from 'react'
import { useForm } from 'react-hook-form'
import { Link } from 'react-router'
import { useAddress } from '../params'
import { api, useApi, useCan, useSave, type Source } from '../api'
import { FIELDS } from './People'
import { ago, CATEGORY, formatValue, METHOD, plural, STATUS } from '../format'
import { Button, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, sourceColour, SourceTag, Status } from '../ui'

const ROW = 56
/** De onde vem cada dado, à primeira vista: a faixa é mais larga quanto mais pessoas a fonte traz e só corre na fonte em dia. A tabela logo abaixo traz o mesmo, com os detalhes. */
function LivingNetwork({ list }: { list: Source[] }) {
  const shown = [...list].sort((a, b) => Number(b.active) - Number(a.active) || b.people - a.people).slice(0, 8), height = shown.length * ROW
  const most = Math.max(1, ...shown.map((s) => s.people)), wide = shown.map((s) => Math.max(1.5, s.people / most * 26)), sum = wide.reduce((a, b) => a + b, 0)
  let at = (height - sum) / 2
  const flows = shown.map((s, i) => { const from = i * ROW + ROW / 2, to = at + wide[i]! / 2; at += wide[i]!; return { s, width: wide[i]!, d: `M0 ${from}C130 ${from} 170 ${to} 300 ${to}`, on: s.active && !s.stale && s.people > 0 } })
  return (
    <div className="network no-print">
      <ul>{shown.map((s) => (
        <li key={s.id}><Link to={'/pessoas?source=' + s.id}><SourceTag id={s.id} name={s.name} /><strong>{s.people.toLocaleString('pt-BR')}</strong>
          <small className={s.active && s.stale ? 'late' : ''}>{!s.active ? 'Pausada' : s.stale ? 'Desatualizada, ' + ago(s.lastReceivedAt!) : s.lastReceivedAt ? 'Recebido ' + ago(s.lastReceivedAt) : 'Nada recebido ainda'}</small></Link></li>
      ))}</ul>
      <svg viewBox={`0 0 300 ${height}`} preserveAspectRatio="none" aria-hidden="true" style={{ height }}>
        {flows.map(({ s, width, d, on }) => <g key={s.id} style={{ color: sourceColour(s.id) }} data-on={on}><path d={d} strokeWidth={width} />{on && <path className="run" d={d} pathLength={100} />}</g>)}
      </svg>
      <div className="hub" style={{ '--h': `${sum + 24}px` } as CSSProperties}><b>Cadastro da empresa</b><small>{plural(flows.filter((f) => f.on).length, 'fonte em dia', 'fontes em dia')}</small></div>
    </div>
  )
}

export function Sources() {
  const can = useCan()
  const [editing, setEditing] = useState<Source | 'new'>()
  return (
    <>
      <PageHead title="Fontes de dados" lead="Os sistemas e planilhas de onde vêm as informações da empresa.">
        {can('SOURCES_MANAGE') && <Button kind="primary" onClick={() => setEditing('new')}>Registrar fonte</Button>}
      </PageHead>
      <Loaded query={useApi<Source[]>('/sources')}>
        {(list) => (<>
          {list.length > 1 && <LivingNetwork list={list} />}
          <div className="table-wrap">
            <table>
              <thead><tr><th>Fonte</th><th>Categoria</th><th>Forma</th><th>Colaboradores</th><th>Último recebimento</th><th>Situação</th><th><span className="sr">Ações</span></th></tr></thead>
              <tbody>
                {list.map((s) => (
                  <tr key={s.id}>
                    <td><SourceTag id={s.id} name={s.name} /><small>{s.vendor ?? (s.builtin ? 'NEXUS PEOPLE' : '')}</small></td>
                    <td>{CATEGORY[s.category]}</td><td>{METHOD[s.method]}</td>
                    <td><Link to={'/pessoas?source=' + s.id}>{s.people.toLocaleString('pt-BR')}</Link></td>
                    <td>{s.lastReceivedAt ? ago(s.lastReceivedAt) : 'Nada ainda'}{s.freshnessDays && <small>Esperado a cada {plural(s.freshnessDays, 'dia', 'dias')}</small>}</td>
                    <td><Status tone={!s.active ? 'off' : s.stale ? 'warn' : 'ok'}>{!s.active ? 'Pausada' : s.stale ? 'Desatualizada' : 'Ativa'}</Status></td>
                    <td className="row-actions">{!s.builtin && s.active && can('IMPORTS_RUN') && <Link className="btn btn-quiet" to={'/integracoes/importacoes?fonte=' + s.id}>Importar</Link>}{!s.builtin && s.method === 'API' && can('SOURCES_MANAGE') && <Link className="btn btn-quiet" to={'/integracoes/conexao/' + s.id}>Conexão</Link>}{!s.builtin && can('SOURCES_MANAGE') && <Button kind="quiet" aria-label={`Editar ${s.name}`} onClick={() => setEditing(s)}>Editar</Button>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>)}
      </Loaded>
      {editing && <SourceForm source={editing === 'new' ? undefined : editing} onClose={() => setEditing(undefined)} />}
    </>
  )
}

function SourceForm({ source, onClose }: { source?: Source; onClose: () => void }) {
  const defaults = {
    name: source?.name ?? '', vendor: source?.vendor ?? '', category: source?.category ?? 'PAYROLL', method: source?.method ?? 'FILE',
    freshnessDays: source?.freshnessDays?.toString() ?? '', notes: source?.notes ?? '', active: source?.active ?? true,
  }
  const form = useForm({ defaultValues: defaults })
  type Values = typeof defaults
  const save = useSave((v: Values) => api(source ? 'PUT' : 'POST', '/sources' + (source ? '/' + source.id : ''), { ...v, freshnessDays: v.freshnessDays ? Number(v.freshnessDays) : null }), 'Fonte salva.', onClose)
  return (
    <Dialog title={source ? 'Editar fonte' : 'Registrar fonte'} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Input label="Nome" required placeholder="Folha de pagamento" {...form.register('name')} />
        <Input label="Fornecedor" {...form.register('vendor')} />
        <div className="grid">
          <Select label="Categoria" options={Object.entries(CATEGORY)} {...form.register('category')} />
          <Select label="Como os dados chegam" options={Object.entries(METHOD).filter(([m]) => (m !== 'WEBHOOK' && m !== 'DATABASE') || m === source?.method)} {...form.register('method')} />
        </div>
        <Input label="Atualização esperada, em dias" type="number" min={1} max={3650} hint="Passado esse prazo sem receber dados, a fonte aparece como desatualizada." {...form.register('freshnessDays')} />
        <Field label="Observações" hint="Não registre senhas nem chaves de acesso aqui.">{(ids) => <textarea rows={3} {...ids} {...form.register('notes')} />}</Field>
        <label className="toggle"><input type="checkbox" {...form.register('active')} />Fonte ativa</label>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

export function Authorities() {
  const can = useCan()
  const sources = useApi<Source[]>('/sources')
  const query = useApi<{ field: string; label: string; sensitive: boolean; sourceId: string | null }[]>('/authorities')
  const save = useSave((v: { field: string; sourceId: string | null }) => api('PUT', '/authorities/' + v.field, { sourceId: v.sourceId }), 'Fonte oficial atualizada.')
  const ask = useSave(async (v: { field: string; label: string; sourceId: string | null }) => {
    const n = v.sourceId ? (await api<{ people: number }>('GET', `/authorities/${v.field}/effect?source=${v.sourceId}`)).people : 0
    if (n === 0 || confirm(`${v.label}: ${plural(n, 'pessoa passa', 'pessoas passam')} a mostrar o valor desta fonte. Continuar?`)) save.mutate({ field: v.field, sourceId: v.sourceId })
  })
  return (
    <>
      <PageHead title="Fonte oficial por campo" lead="Quando duas fontes informam valores diferentes, vale o da fonte oficial. Sem fonte oficial, a divergência fica pendente até alguém decidir." />
      <ErrorNote error={save.error ?? ask.error} />
      <Loaded query={query}>
        {(list) => (
          <div className="table-wrap narrow">
            <table>
              <thead><tr><th>Campo</th><th>Fonte oficial</th></tr></thead>
              <tbody>
                {list.map((a) => (
                  <tr key={a.field}>
                    <td><b>{a.label}</b>{a.sensitive && <small>Dado sensível</small>}</td>
                    <td>
                      <select aria-label={`Fonte oficial de ${a.label}`} disabled={!can('SOURCES_MANAGE') || save.isPending || ask.isPending} value={a.sourceId ?? ''} onChange={(e) => ask.mutate({ field: a.field, label: a.label, sourceId: e.target.value || null })}>
                        <option value="">Nenhuma, decidir caso a caso</option>
                        {sources.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
                      </select>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Loaded>
    </>
  )
}

interface ComparedPerson { id: string; fullName: string; department: string | null; status: string }
interface Comparison {
  both: number; onlyA: ComparedPerson[]; totalOnlyA: number; onlyB: ComparedPerson[]; totalOnlyB: number; totalDifferences: number
  differences: { id: string; fullName: string; field: string; label: string; a: string | null; b: string | null }[]
}

export function Compare() {
  const sources = useApi<Source[]>('/sources')
  const [params, setParams] = useAddress()
  const a = params.get('a') ?? '', b = params.get('b') ?? ''
  const query = useApi<Comparison>(`/sources/compare?a=${a}&b=${b}`, !!a && !!b && a !== b)
  const name = (id: string) => sources.data?.find((s) => s.id === id)?.name ?? ''
  const pick = (key: 'a' | 'b', label: string) => <Select label={label} empty="Escolha…" options={sources.data?.filter((s) => s.active).map((s) => [s.id, s.name]) ?? []} value={params.get(key) ?? ''} onChange={(e) => setParams((p) => { p.set(key, e.target.value); return p }, { replace: true })} />
  return (
    <>
      <PageHead title="Comparar fontes" lead="Quem está em um sistema e falta no outro, e o que os dois informam de forma diferente. Considera quem está no quadro hoje." />
      <div className="filters">{pick('a', 'Uma fonte')}{pick('b', 'Outra fonte')}</div>
      {!a || !b || a === b ? <Empty title="Escolha duas fontes diferentes"><p>Por exemplo, a folha e o plano de saúde.</p></Empty> : (
        <Loaded query={query}>
          {(c) => (
            <>
              <p className="count">{plural(c.both, 'pessoa está', 'pessoas estão')} nas duas fontes.</p>
              <Only title={`Em ${name(a)}, mas não em ${name(b)}`} list={c.onlyA} total={c.totalOnlyA} />
              <Only title={`Em ${name(b)}, mas não em ${name(a)}`} list={c.onlyB} total={c.totalOnlyB} />
              <Part title="Informações diferentes" none="Nenhuma." total={c.totalDifferences} shown={c.differences.length}>
                <thead><tr><th>Colaborador</th><th>Campo</th><th>{name(a)}</th><th>{name(b)}</th></tr></thead>
                <tbody>{c.differences.map((d) => {
                  const type = FIELDS.find((f) => f.field === d.field)?.type ?? 'TEXT'
                  return <tr key={d.id + d.field}><td><Link to={'/pessoas/' + d.id}><b>{d.fullName}</b></Link></td><td>{d.label}</td>{[d.a, d.b].map((v, i) => <td key={i}>{v === null ? <span className="muted">Valor sensível</span> : formatValue(type, v)}</td>)}</tr>
                })}</tbody>
              </Part>
            </>
          )}
        </Loaded>
      )}
    </>
  )
}

const Only = ({ title, list, total }: { title: string; list: ComparedPerson[]; total: number }) => (
  <Part title={title} total={total} shown={list.length}>
    <thead><tr><th>Colaborador</th><th>Departamento</th><th>Situação</th></tr></thead>
    <tbody>{list.map((p) => <tr key={p.id}><td><Link to={'/pessoas/' + p.id}><b>{p.fullName}</b></Link></td><td>{p.department ?? '—'}</td><td>{STATUS[p.status]}</td></tr>)}</tbody>
  </Part>
)

const Part = ({ title, total, shown, none = 'Ninguém.', children }: { title: string; total: number; shown: number; none?: string; children: ReactNode }) => (
  <section className="runs"><h2>{title} ({total.toLocaleString('pt-BR')})</h2>
    {total === 0 ? <p className="calm">{none}</p> : <div className="table-wrap"><table>{children}</table></div>}
    {total > shown && <p className="muted">Mostrando os primeiros {shown}.</p>}
  </section>
)
