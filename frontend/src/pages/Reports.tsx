import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { useSearchParams } from 'react-router'
import { api, download, useApi, useCan, useSave, useStructure, type Source, type StructureKind } from '../api'
import { formatDate, plural, STATUS_FILTER } from '../format'
import { Button, CheckList, Empty, ErrorNote, Input, Loaded, PageHead, Select } from '../ui'
import { SaveView, type View } from './Overview'

interface Definition { columns: string[]; groupBy: string[]; filter: Record<string, string> }
interface Option { id: string; label: string; groupable: boolean }
interface Result { headers: string[]; rows: (string | number | null)[][]; total: number }

const START: Definition = { columns: ['FULL_NAME', 'DEPARTMENT', 'POSITION', 'HIRED_ON', 'STATUS'], groupBy: [], filter: { status: 'ACTIVE' } }
const cell = (v: string | number | null) => (v === null ? '—' : typeof v === 'number' ? v.toLocaleString('pt-BR') : /^\d{4}-\d\d-\d\d$/.test(v) ? formatDate(v) : v)

/** Relatório que chega pronto pelo endereço. */
function shared(text: string | null): Definition | null {
  try {
    const d = JSON.parse(text ?? 'null') as Definition | null
    return d && Array.isArray(d.columns) && Array.isArray(d.groupBy) && typeof d.filter === 'object' ? d : null
  } catch { return null }
}

export function Reports() {
  const can = useCan()
  const structure = useStructure()
  const columns = useApi<Option[]>('/reports/columns')
  const sources = useApi<Source[]>('/sources', can('SOURCES_VIEW'))
  const views = useApi<View<Definition>[]>('/views?kind=REPORT')
  const [params, setParams] = useSearchParams()
  const [draft, setDraft] = useState<Definition | null>(null)
  const [saving, setSaving] = useState<'new' | 'edit' | null>(null)
  const current = views.data?.find((v) => v.id === params.get('relatorio'))
  const d = draft ?? current?.definition ?? shared(params.get('definicao')) ?? START
  const grouped = d.groupBy.length > 0
  const result = useQuery({ queryKey: ['report', d], queryFn: () => api<Result>('POST', '/reports/run', d), placeholderData: keepPreviousData, enabled: grouped || d.columns.length > 0 })
  const file = useSave((format: string) => download('/reports/export?format=' + format, d))
  const printed = useSave(() => api('POST', '/reports/printed', { title: current?.name ?? 'Relatório avulso' }), undefined, () => print())
  const remove = useSave(() => api('DELETE', '/views/' + current!.id), 'Relatório excluído.', () => { setParams({}); setDraft(null) })
  const filter = (name: string, value: string) => { const { [name]: _, ...rest } = d.filter; setDraft({ ...d, filter: value ? { ...rest, [name]: value } : rest }) }
  const list = (label: string, name: string, kind: StructureKind, empty: string) => <Select label={label} empty={empty} options={structure.data?.[kind].map((i) => [i.id, i.name]) ?? []} value={d.filter[name] ?? ''} onChange={(e) => filter(name, e.target.value)} />
  const date = (label: string, name: string) => <Input label={label} type="date" value={d.filter[name] ?? ''} onChange={(e) => filter(name, e.target.value)} />
  return (
    <>
      <PageHead title={current?.name ?? 'Relatórios'} lead="Escolha o que listar ou agrupe para contar. CPF e salário não entram em relatórios.">
        {views.data && views.data.length > 0 && (
          <select aria-label="Relatório salvo" value={current?.id ?? ''} onChange={(e) => { setDraft(null); setParams(e.target.value ? { relatorio: e.target.value } : {}) }}>
            <option value="">Novo relatório</option>{views.data.map((v) => <option key={v.id} value={v.id}>{v.name}</option>)}
          </select>
        )}
        <Button onClick={() => setSaving(current?.mine ? 'edit' : 'new')}>Salvar</Button>
        {current?.mine && <Button kind="danger" busy={remove.isPending} onClick={() => confirm(`Excluir o relatório “${current.name}”?`) && remove.mutate(undefined)}>Excluir</Button>}
      </PageHead>
      <ErrorNote error={remove.error} />
      {params.get('relatorio') && views.data && !current && <p className="note note-warn">Este relatório foi excluído ou não está mais compartilhado com você.</p>}
      <Loaded query={columns}>
        {(options) => (
          <div className="report-builder no-print">
            <div className="filters">
              <Select label="Situação" empty="Todas" options={Object.entries(STATUS_FILTER)} value={d.filter.status ?? ''} onChange={(e) => filter('status', e.target.value)} />
              {list('Departamento', 'department', 'DEPARTMENTS', 'Todos')}{list('Unidade', 'unit', 'UNITS', 'Todas')}{list('Cargo', 'position', 'POSITIONS', 'Todos')}{list('Centro de custo', 'costCenter', 'COST_CENTERS', 'Todos')}
              {sources.data && <Select label="Fonte" empty="Todas" options={sources.data.map((s) => [s.id, s.name])} value={d.filter.source ?? ''} onChange={(e) => filter('source', e.target.value)} />}
              {date('Admissão desde', 'hiredFrom')}{date('Admissão até', 'hiredTo')}{date('Desligamento desde', 'terminatedFrom')}{date('Desligamento até', 'terminatedTo')}
            </div>
            <Select label="Mostrar" value={grouped ? 'group' : 'list'} options={[['list', 'Uma linha por pessoa'], ['group', 'Contagem por grupo']]} onChange={(e) => setDraft({ ...d, groupBy: e.target.value === 'group' ? ['DEPARTMENT'] : [] })} />
            {grouped ? (
              <CheckList legend="Agrupar por (até 3)" options={options.filter((o) => o.groupable).map((o) => [o.id, o.label])} value={d.groupBy} onChange={(v) => v.length > 0 && v.length <= 3 && setDraft({ ...d, groupBy: v })} />
            ) : (
              <CheckList legend="Colunas, na ordem em que você marcar" options={options.map((o) => [o.id, o.label])} value={d.columns} onChange={(v) => setDraft({ ...d, columns: v })} />
            )}
          </div>
        )}
      </Loaded>
      {!grouped && d.columns.length === 0 ? <Empty title="Marque ao menos uma coluna" /> : (
        <Loaded query={result}>
          {(r) => (
            <section>
              <div className="page-head"><p className="count">{grouped ? plural(r.total, 'grupo', 'grupos') : plural(r.total, 'colaborador', 'colaboradores')}{r.total > r.rows.length && `. Mostrando os primeiros ${r.rows.length}; ${can('REPORTS_EXPORT') ? 'a exportação traz todos' : 'filtre para ver os demais'}.`}</p>
                <div className="actions no-print">
                  {can('REPORTS_EXPORT') && <><Button busy={file.isPending} onClick={() => file.mutate('XLSX')}>Baixar XLSX</Button><Button busy={file.isPending} onClick={() => file.mutate('CSV')}>Baixar CSV</Button></>}
                  {can('REPORTS_EXPORT') && r.total <= r.rows.length && <Button busy={printed.isPending} onClick={() => printed.mutate(undefined)}>Imprimir ou PDF</Button>}
                  {!can('REPORTS_EXPORT') && <span className="muted">O seu perfil não exporta nem imprime relatórios.</span>}
                </div></div>
              <ErrorNote error={file.error ?? printed.error ?? result.error} />
              {r.rows.length === 0 ? <Empty title="Nada corresponde a esses filtros" /> : (
                <div className="table-wrap"><table>
                  <thead><tr>{r.headers.map((h) => <th key={h}>{h}</th>)}</tr></thead>
                  <tbody>{r.rows.map((row, i) => <tr key={i}>{row.map((v, j) => <td key={j}>{cell(v)}</td>)}</tr>)}</tbody>
                </table></div>
              )}
            </section>
          )}
        </Loaded>
      )}
      {saving && <SaveView kind="REPORT" title="Salvar relatório" view={saving === 'edit' ? current : undefined} definition={d} onClose={() => setSaving(null)} onSaved={(id) => { setDraft(null); setSaving(null); setParams({ relatorio: id }) }} />}
    </>
  )
}
