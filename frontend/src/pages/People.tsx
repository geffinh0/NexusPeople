import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { api, useApi, useCan, useSave, useStructure, type FieldType, type Source, type StructureKind } from '../api'
import { ago, formatDate, parseMoney, plural, STATUS } from '../format'
import { Button, Empty, ErrorNote, Input, Loaded, PageHead, Select, Status } from '../ui'

interface Row { id: string; fullName: string; status: string; hiredOn: string | null; department: string | null; unit: string | null; position: string | null; conflicts: number; sources: number; updatedAt: string }
const PAGE = 50
/** Filtros que só chegam por um indicador. */
const CONTEXT: [string, string[]][] = [['Admissão de', ['hiredFrom', 'hiredTo']], ['Desligamento de', ['terminatedFrom', 'terminatedTo']], ['No quadro em', ['onDate']], ['Um só cargo', ['position']], ['Sem data de admissão ou desligamento', ['undated']]]

export function People() {
  const can = useCan()
  const [params, setParams] = useSearchParams()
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
  const filtered = [...params.keys()].some((k) => k !== 'page')
  const options = (kind: StructureKind): [string, string][] => structure.data?.[kind].map((i) => [i.id, i.name]) ?? []

  return (
    <>
      <PageHead title="Pessoas">{can('PEOPLE_EDIT') && <Link className="btn btn-primary" to="/pessoas/nova">Cadastrar colaborador</Link>}</PageHead>
      <div className="filters" role="search">
        <Input label="Buscar" type="search" placeholder="Nome ou matrícula" value={text} onChange={(e) => setText(e.target.value)} />
        <Select label="Situação" empty="Todas" options={Object.entries(STATUS)} value={params.get('status') ?? ''} onChange={(e) => set('status', e.target.value)} />
        <Select label="Departamento" empty="Todos" options={options('DEPARTMENTS')} value={params.get('department') ?? ''} onChange={(e) => set('department', e.target.value)} />
        <Select label="Unidade" empty="Todas" options={options('UNITS')} value={params.get('unit') ?? ''} onChange={(e) => set('unit', e.target.value)} />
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
            <p className="count">{plural(total, 'colaborador', 'colaboradores')}</p>
            <div className="table-wrap">
              <table>
                <thead><tr><th>Nome</th><th>Departamento</th><th>Unidade</th><th>Admissão</th><th>Situação</th><th>Fontes</th><th>Atualizado</th></tr></thead>
                <tbody>
                  {items.map((r) => (
                    <tr key={r.id}>
                      <td><Link to={'/pessoas/' + r.id}><b>{r.fullName}</b></Link><small>{r.position ?? 'Cargo não informado'}</small></td>
                      <td>{r.department ?? '—'}</td><td>{r.unit ?? '—'}</td><td>{r.hiredOn ? formatDate(r.hiredOn) : '—'}</td>
                      <td><Status tone={r.status === 'ACTIVE' ? 'ok' : r.status === 'ON_LEAVE' ? 'warn' : 'off'}>{STATUS[r.status]}</Status></td>
                      <td>{r.sources} {r.conflicts > 0 && <Status tone="warn">{plural(r.conflicts, 'divergência', 'divergências')}</Status>}</td>
                      <td>{ago(r.updatedAt)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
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
    </>
  )
}

export const FIELDS: { field: string; label: string; type: FieldType; sensitive?: boolean; kind?: StructureKind }[] = [
  { field: 'FULL_NAME', label: 'Nome completo', type: 'TEXT' }, { field: 'CPF', label: 'CPF', type: 'CPF', sensitive: true },
  { field: 'EMAIL', label: 'E-mail corporativo', type: 'EMAIL' }, { field: 'STATUS', label: 'Situação', type: 'STATUS' },
  { field: 'HIRED_ON', label: 'Admissão', type: 'DATE' }, { field: 'TERMINATED_ON', label: 'Desligamento', type: 'DATE' },
  { field: 'UNIT', label: 'Unidade', type: 'REFERENCE', kind: 'UNITS' }, { field: 'DEPARTMENT', label: 'Departamento', type: 'REFERENCE', kind: 'DEPARTMENTS' },
  { field: 'POSITION', label: 'Cargo', type: 'REFERENCE', kind: 'POSITIONS' }, { field: 'COST_CENTER', label: 'Centro de custo', type: 'REFERENCE', kind: 'COST_CENTERS' },
  { field: 'WORK_SCHEDULE', label: 'Jornada', type: 'TEXT' }, { field: 'SALARY', label: 'Salário', type: 'MONEY', sensitive: true },
]

/** Controle adequado ao tipo do campo. Usado no cadastro e na edição de um único campo. */
export function ValueInput({ field, ...rest }: { field: string } & React.InputHTMLAttributes<HTMLInputElement> & React.SelectHTMLAttributes<HTMLSelectElement>) {
  const structure = useStructure()
  const spec = FIELDS.find((f) => f.field === field)!
  if (spec.type === 'STATUS') return <Select label={spec.label} options={Object.entries(STATUS)} {...rest} />
  if (spec.kind) return <Select label={spec.label} empty="Não informado" options={structure.data?.[spec.kind].filter((i) => i.active || i.id === rest.value || i.id === rest.defaultValue).map((i) => [i.id, i.name]) ?? []} {...rest} />
  return <Input label={spec.label} type={spec.type === 'DATE' ? 'date' : spec.type === 'EMAIL' ? 'email' : 'text'} inputMode={spec.type === 'MONEY' ? 'decimal' : spec.type === 'CPF' ? 'numeric' : undefined}
    placeholder={spec.type === 'MONEY' ? '0,00' : undefined} autoComplete="off" {...rest} />
}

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
  const save = useSave(({ sourceId, externalId, ...raw }: Record<string, string>) => api<{ id: string }>('POST', '/people', {
    sourceId, externalId, values: Object.fromEntries(Object.entries(raw).filter(([, v]) => v).map(([k, v]) => [k, toApi(k, v)])),
  }), 'Colaborador cadastrado.', ({ id }) => navigate('/pessoas/' + id))
  return (
    <form className="panel" onSubmit={form.handleSubmit((v) => save.mutate(v))}>
      <div className="grid">
        <SourceSelect sources={sources} {...form.register('sourceId')} />
        <Input label="Matrícula nesta fonte" hint="Liga este cadastro ao registro do sistema de origem." autoComplete="off" {...form.register('externalId')} />
      </div>
      <hr />
      <div className="grid">
        {FIELDS.filter((f) => !f.sensitive || can('PEOPLE_SENSITIVE')).map((f) => <ValueInput key={f.field} field={f.field} required={f.field === 'FULL_NAME'} {...form.register(f.field)} />)}
      </div>
      <ErrorNote error={save.error} />
      <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Cadastrar</Button><Link className="btn btn-quiet" to="/pessoas">Cancelar</Link></div>
    </form>
  )
}
