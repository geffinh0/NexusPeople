import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { api, saveFile, useApi, useCan, useSave, useStructure, type Source } from '../api'
import { ago, formatDateTime, formatValue, plural, STATUS, STATUS_INPUT, today } from '../format'
import { Button, Empty, ErrorNote, Input, Loaded, PageHead, Select, SourceTag, Status } from '../ui'
import { BulkStatus, useBulk } from '../bulk'
import { FIELDS } from './People'

type Outcome = 'CREATE' | 'UPDATE' | 'UNCHANGED' | 'PENDING' | 'SKIPPED' | 'FAILED'
type Counts = Partial<Record<Outcome, number>>
interface Decision { action: 'CREATE' | 'LINK' | 'SKIP'; employeeId?: string }
interface Options {
  sheet: string | null; headerLine: number | null; columns: Record<string, string>; dateOrder: 'DMY' | 'MDY'; blankRemoves: boolean
  values: Record<string, Record<string, string>>; decisions: Record<string, Decision>; sameName: boolean
}
interface Line {
  line: number; externalId: string | null; name: string | null; outcome: Outcome; messages: string[]
  cells: { label: string; before: string | null; after: string | null }[]; candidates: { id: string; name: string }[]; employeeId: string | null
}
interface Preview {
  id: string; fileName: string; sourceId: string; sourceName: string; sameFileAt: string | null; fromTemplate: boolean; sheets: string[]; options: Options
  columns: { index: number; header: string; samples: string[] }[]; problem: string | null; counts: Counts; lines: Line[]
  unknown: Record<string, { text: string; lines: number }[]>; translated: Record<string, { text: string; value: string; lines: number }[]>; absent: { id: string; name: string }[]; absentTotal: number; latestMonth: string | null
}
interface Run {
  id: string; fileName: string; sourceId: string; sourceName: string; status: 'DRAFT' | 'DONE' | 'DISCARDED' | 'EXPIRED'; actor: string; mine: boolean
  createdAt: string; finishedAt: string | null; created: number; updated: number; unchanged: number; skipped: number; pending: number; failed: number
}
interface Issue { line: number; kind: string; externalId: string | null; name: string | null; messages: string[] }

const OUTCOME: Record<Outcome, string> = { FAILED: 'Com erro', PENDING: 'Para decidir', CREATE: 'Novos', UPDATE: 'Atualizações', UNCHANGED: 'Sem mudança', SKIPPED: 'Ignoradas' }
const ORDER: Outcome[] = ['FAILED', 'PENDING', 'CREATE', 'UPDATE', 'UNCHANGED', 'SKIPPED']
const RUN_STATUS = { DRAFT: 'Rascunho', DONE: 'Concluída', DISCARDED: 'Descartada', EXPIRED: 'Expirada' }
const monthName = (m: string) => m.split('-').reverse().join('/')
const returns = (l: Line) => l.messages.some((m) => m.startsWith('Esta fonte já tinha informado o desligamento'))
/** Datas e situações chegam como código. */
const show = (v: string | null) => (v == null || v === '' ? 'vazio' : /^\d{4}-\d\d-\d\d$/.test(v) ? v.split('-').reverse().join('/') : STATUS[v] ?? v)

export function Imports() {
  const can = useCan()
  const [params] = useSearchParams()
  const history = useApi<Run[]>('/imports')
  return (
    <>
      <PageHead title="Importações" lead="Envie a exportação de um sistema. Você confere tudo antes de gravar." />
      {can('IMPORTS_RUN') && <Upload initial={params.get('fonte') ?? ''} />}
      <section className="runs">
        <h2>Histórico</h2>
        <Discard runs={history.data ?? []} />
        <Loaded query={history}>
          {(list) => list.length === 0 ? <Empty title="Nenhuma importação ainda" /> : (
            <div className="table-wrap">
              <table>
                <thead><tr><th>Arquivo</th><th>Fonte</th><th>Quando</th><th>Novos</th><th>Atualizados</th><th>Não importados</th><th>Situação</th></tr></thead>
                <tbody>
                  {list.map((r) => (
                    <tr key={r.id}>
                      <td><Link to={'/integracoes/importacoes/' + r.id}><b>{r.fileName}</b></Link><small>{r.actor}</small></td>
                      <td><SourceTag id={r.sourceId} name={r.sourceName} /></td>
                      <td title={formatDateTime(r.createdAt)}>{ago(r.createdAt)}</td>
                      <td>{r.status === 'DONE' ? r.created : '—'}</td><td>{r.status === 'DONE' ? r.updated : '—'}</td><td>{r.status === 'DONE' ? r.failed + r.pending : '—'}</td>
                      <td><Status tone={r.status === 'DONE' ? (r.failed + r.pending > 0 ? 'warn' : 'ok') : r.status === 'DRAFT' ? 'warn' : 'off'}>{r.status === 'DONE' && r.failed + r.pending > 0 ? 'Concluída em parte' : RUN_STATUS[r.status]}</Status></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </Loaded>
      </section>
    </>
  )
}

/** Rascunhos esquecidos se acumulam, sobretudo os trazidos por testes de conexão. */
function Discard({ runs }: { runs: Run[] }) {
  const bulk = useBulk()
  const mine = runs.filter((r) => r.mine && r.status === 'DRAFT')
  if (mine.length < 2 && !bulk.outcome) return null
  return <><BulkStatus bulk={bulk} />{mine.length > 1 && <p><Button busy={bulk.busy} onClick={() => confirm(`Descartar os seus ${mine.length} rascunhos? Os arquivos são apagados e nada do que já foi importado muda.`) && bulk.run(mine.map((r) => ({ id: r.id, name: r.fileName })), (t) => api('POST', `/imports/${t.id}/discard`))}>Descartar meus {mine.length} rascunhos</Button></p>}</>
}

function Upload({ initial }: { initial: string }) {
  const sources = useApi<Source[]>('/sources', true)
  const navigate = useNavigate()
  const form = useForm<{ sourceId: string; file: FileList }>({ defaultValues: { sourceId: initial } })
  const send = useSave((v: { sourceId: string; file: FileList }) => {
    const data = new FormData()
    data.set('sourceId', v.sourceId)
    data.set('file', v.file[0]!)
    return api<{ id: string }>('POST', '/imports', data)
  }, undefined, ({ id }) => navigate('/integracoes/importacoes/' + id))
  return (
    <Loaded query={sources}>
      {(all) => {
        const list = all.filter((s) => s.active && !s.builtin)
        if (list.length === 0) return <Empty title="Registre primeiro a fonte do arquivo"><p>Cada importação pertence a um sistema, como a folha ou o ponto.</p><Link className="btn btn-primary" to="/integracoes">Ir para fontes de dados</Link></Empty>
        return (
          <form className="panel upload" onSubmit={form.handleSubmit((v) => send.mutate(v))}>
            <div className="grid">
              <Select label="De qual fonte é o arquivo?" required empty="Escolha…" options={list.map((s) => [s.id, s.name])} {...form.register('sourceId')} />
              <Input label="Arquivo" type="file" required accept=".csv,.txt,.xlsx" hint="XLSX ou CSV, até 10 MB e 10 mil linhas." {...form.register('file')} />
            </div>
            <ErrorNote error={send.error} />
            <div className="form-actions"><Button type="submit" kind="primary" busy={send.isPending}>{send.isPending ? 'Lendo o arquivo…' : 'Enviar e conferir'}</Button></div>
          </form>
        )
      }}
    </Loaded>
  )
}

export function ImportPage() {
  const { id } = useParams()
  return (
    <Loaded query={useApi<Run>('/imports/' + id)}>
      {(run) => run.status === 'DRAFT' ? <Review key={run.id} id={run.id} /> : run.status === 'DONE' ? <Result run={run} /> : (
        <Empty title={run.status === 'EXPIRED' ? 'Este rascunho expirou' : 'Esta importação foi descartada'}><p>O arquivo já foi apagado. Para continuar, envie-o de novo.</p><Link to="/integracoes/importacoes">Voltar às importações</Link></Empty>
      )}
    </Loaded>
  )
}

function Review({ id }: { id: string }) {
  const can = useCan()
  const navigate = useNavigate()
  const [options, setOptions] = useState<Options | null>(null)
  const [only, setOnly] = useState<Outcome | null>(null)
  const [page, setPage] = useState(0)
  const [save, setSave] = useState(true)
  const [month, setMonth] = useState(today().slice(0, 7))
  const [revealed, setRevealed] = useState<Record<string, Record<string, string>>>({})
  const template = useRef<{ used: boolean }>(null)
  const query = useQuery({
    queryKey: ['import-preview', id, options, only, page, month], staleTime: Infinity, placeholderData: keepPreviousData,
    queryFn: () => api<Preview>('POST', `/imports/${id}/preview`, { options, only, page, referenceMonth: month }),
  })
  const run = useSave(() => api('POST', `/imports/${id}/run`, { options: options ?? query.data!.options, saveTemplate: save, referenceMonth: Object.values((options ?? query.data!.options).columns).includes('SALARY') ? month : null }), 'Importação concluída.')
  const discard = useSave(() => api('POST', `/imports/${id}/discard`), 'Importação descartada.', () => navigate('/integracoes/importacoes'))
  const reveal = useSave((v: { options: Options; lines: number[] }) => api<Record<string, Record<string, string>>>('POST', `/imports/${id}/sensitive`, v), undefined, (r) => setRevealed((old) => ({ ...old, ...r })))
  if (query.data && !template.current) template.current = { used: query.data.fromTemplate }

  return (
    <>
      <Link className="back" to="/integracoes/importacoes">← Importações</Link>
      <Loaded query={query}>
        {(p) => {
          const o = options ?? p.options
          const change = (part: Partial<Options>) => { setOptions({ ...o, ...part }); setPage(0); setOnly(null); setRevealed({}) }
          const ready = (p.counts.CREATE ?? 0) + (p.counts.UPDATE ?? 0) + (p.counts.UNCHANGED ?? 0)
          const past = !!p.latestMonth && month < p.latestMonth && Object.values(o.columns).includes('SALARY')
          const left = (p.counts.FAILED ?? 0) + (p.counts.PENDING ?? 0)
          return (
            <div aria-busy={query.isFetching} className={query.isPlaceholderData ? 'review updating' : 'review'}>
              <PageHead title={p.fileName} lead={<><SourceTag id={p.sourceId} name={p.sourceName} /> Nada foi gravado ainda.</>}>
                <Button kind="danger" busy={discard.isPending} onClick={() => discard.mutate(undefined)}>Descartar</Button>
              </PageHead>
              <ErrorNote error={query.error ?? discard.error} />
              {p.sameFileAt && <p className="note note-warn">Este mesmo arquivo já foi importado em {formatDateTime(p.sameFileAt)}. Importar de novo não cria pessoas repetidas.</p>}
              {template.current?.used && <p className="note">Usei o mapeamento guardado da última vez que esta fonte enviou um arquivo com estas colunas.</p>}
              <Columns preview={p} options={o} change={change} />
              {p.problem ? <p className="note note-warn" role="status">{p.problem}</p> : (
                <>
                  {Object.keys(p.unknown).length > 0 && <Unknown preview={p} options={o} change={change} />}
                  {Object.keys(p.translated).length > 0 && <Translated preview={p} options={o} change={change} />}
                  <section>
                    <h2>3. Confira as linhas</h2>
                    <div className="outcomes" role="group" aria-label="Filtrar linhas">
                      <button type="button" aria-pressed={only === null} onClick={() => { setOnly(null); setPage(0) }}><b>{ORDER.reduce((n, k) => n + (p.counts[k] ?? 0), 0).toLocaleString('pt-BR')}</b>Todas</button>
                      {ORDER.filter((k) => p.counts[k]).map((k) => (
                        <button type="button" key={k} className={k === 'FAILED' || k === 'PENDING' ? 'attention-count' : ''} aria-pressed={only === k} onClick={() => { setOnly(k); setPage(0) }}><b>{p.counts[k]!.toLocaleString('pt-BR')}</b>{OUTCOME[k]}</button>
                      ))}
                    </div>
                    <div className="filters">
                      {((p.counts.PENDING ?? 0) > 0 || o.sameName) && <label className="toggle"><input type="checkbox" checked={o.sameName} onChange={(e) => setOptions({ ...o, sameName: e.target.checked })} />Quem tem o mesmo nome de uma única pessoa do cadastro é essa pessoa</label>}
                      {can('PEOPLE_SENSITIVE') && p.lines.some((l) => l.cells.some((c) => c.after?.includes('•'))) && (Object.keys(revealed).length > 0
                        ? <Button onClick={() => setRevealed({})}>Ocultar dados sensíveis</Button>
                        : <Button busy={reveal.isPending} title="A consulta fica registrada na auditoria" onClick={() => reveal.mutate({ options: o, lines: p.lines.map((l) => l.line) })}>Mostrar dados sensíveis desta página</Button>)}
                    </div>
                    <ErrorNote error={reveal.error} />
                    <Lines preview={p} decisions={o.decisions} revealed={revealed} decide={(line, d) => {
                      const { [line]: _, ...rest } = o.decisions
                      setOptions({ ...o, decisions: d ? { ...rest, [line]: d } : rest })
                    }} />
                    <Pager page={page} total={only ? p.counts[only] ?? 0 : ORDER.reduce((n, k) => n + (p.counts[k] ?? 0), 0)} go={setPage} />
                    {p.absentTotal > 0 && (
                      <details className="absent"><summary>{plural(p.absentTotal, 'pessoa desta fonte não está', 'pessoas desta fonte não estão')} no arquivo</summary>
                        <p>Nada muda no cadastro delas. Se saíram da empresa, atualize a situação.</p>
                        <ul>{p.absent.map((a) => <li key={a.id}>{can('PEOPLE_VIEW') ? <Link to={'/pessoas/' + a.id}>{a.name}</Link> : a.name}</li>)}</ul>
                        {p.absentTotal > p.absent.length && <p>E mais {p.absentTotal - p.absent.length}.</p>}
                      </details>
                    )}
                  </section>
                  <div className="confirm-bar">
                    <div>
                      <p><b>{plural(ready, 'linha será importada', 'linhas serão importadas')}.</b> {left > 0 && `${plural(left, 'fica', 'ficam')} de fora e ${left === 1 ? 'aparece' : 'aparecem'} no resultado para corrigir.`}</p>
                      <label className="toggle"><input type="checkbox" checked={save} onChange={(e) => setSave(e.target.checked)} />Guardar este mapeamento para os próximos arquivos desta fonte</label>
                      {past && <p className="note note-warn">Esta fonte já enviou a folha de {monthName(p.latestMonth!)}. Como a deste arquivo é mais antiga, só os salários de {monthName(month)} entram, no histórico. O cadastro de ninguém muda.</p>}
                      {Object.values(o.columns).includes('SALARY') && <Input label="Salários de qual mês" type="month" required value={month} max={today().slice(0, 7)} hint="O fechamento usa o salário que valia em cada mês." onChange={(e) => e.target.value && setMonth(e.target.value)} />}
                      <ErrorNote error={run.error} />
                    </div>
                    <Button kind="primary" disabled={ready === 0 || query.isPlaceholderData || query.isError} busy={run.isPending} onClick={() => run.mutate(undefined)}>{run.isPending ? 'Importando…' : 'Importar'}</Button>
                  </div>
                </>
              )}
            </div>
          )
        }}
      </Loaded>
    </>
  )
}

function Pager({ page, total, go }: { page: number; total: number; go: (p: number) => void }) {
  if (total <= 50) return null
  return <nav className="pager" aria-label="Páginas"><Button disabled={page === 0} onClick={() => go(page - 1)}>Anterior</Button><span>Página {page + 1} de {Math.ceil(total / 50)}</span><Button disabled={(page + 1) * 50 >= total} onClick={() => go(page + 1)}>Próxima</Button></nav>
}

function Columns({ preview: p, options: o, change }: { preview: Preview; options: Options; change: (part: Partial<Options>) => void }) {
  const can = useCan()
  const [line, setLine] = useState(String(o.headerLine ?? 1))
  useEffect(() => setLine(String(o.headerLine ?? 1)), [o.headerLine])
  const targets: [string, string][] = [['EXTERNAL_ID', 'Matrícula nesta fonte'], ...FIELDS.filter((f) => !f.sensitive || can('PEOPLE_SENSITIVE')).map((f): [string, string] => [f.field, f.label])]
  const set = (index: number, target: string) => {
    const columns = Object.fromEntries(Object.entries(o.columns).filter(([i, t]) => Number(i) !== index && t !== target))
    change({ columns: target ? { ...columns, [index]: target } : columns, decisions: {} })
  }
  const dates = Object.values(o.columns).some((t) => t === 'HIRED_ON' || t === 'TERMINATED_ON')
  return (
    <section>
      <h2>1. Diga o que é cada coluna</h2>
      <div className="table-wrap">
        <table className="mapping">
          <thead><tr><th>Coluna do arquivo</th><th>Exemplos</th><th>Informação no NEXUS PEOPLE</th></tr></thead>
          <tbody>
            {p.columns.map((c) => (
              <tr key={c.index} className={o.columns[c.index] ? '' : 'ignored'}>
                <td><b>{c.header}</b></td><td className="detail">{c.samples.join(' · ') || 'vazia'}</td>
                <td><select aria-label={`Destino da coluna ${c.header}`} value={o.columns[c.index] ?? ''} onChange={(e) => set(c.index, e.target.value)}>
                  <option value="">Não importar</option>{targets.map(([v, t]) => <option key={v} value={v}>{t}</option>)}
                </select></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="filters settings">
        {p.sheets.length > 1 && <Select label="Aba" options={p.sheets.map((s) => [s, s])} value={o.sheet ?? ''} onChange={(e) => change({ sheet: e.target.value, headerLine: null, columns: {}, decisions: {} })} />}
        <Input label="Linha do cabeçalho" type="number" min={1} value={line} onChange={(e) => setLine(e.target.value)} onBlur={() => Number(line) > 0 && Number(line) !== o.headerLine && change({ headerLine: Number(line), columns: {}, decisions: {} })} />
        {dates && <Select label="Formato das datas" options={[['DMY', 'dia/mês/ano'], ['MDY', 'mês/dia/ano']]} value={o.dateOrder} onChange={(e) => change({ dateOrder: e.target.value as Options['dateOrder'] })} />}
        <label className="toggle"><input type="checkbox" checked={o.blankRemoves} onChange={(e) => change({ blankRemoves: e.target.checked })} />Célula vazia apaga o que esta fonte tinha informado</label>
      </div>
    </section>
  )
}

/** O que foi reconhecido por aproximação: quase sempre certo, mas a pessoa precisa poder ver e corrigir. */
function Translated({ preview: p, options: o, change }: { preview: Preview; options: Options; change: (part: Partial<Options>) => void }) {
  const structure = useStructure()
  const total = Object.values(p.translated).reduce((n, l) => n + l.length, 0)
  return (
    <details className="absent">
      <summary>{plural(total, 'texto do arquivo foi traduzido', 'textos do arquivo foram traduzidos')} para os nomes usados aqui</summary>
      <div className="structure">
        {Object.entries(p.translated).map(([field, texts]) => {
          const spec = FIELDS.find((f) => f.field === field)!
          const choices: [string, string][] = spec.kind ? structure.data?.[spec.kind].map((i) => [i.id, i.name]) ?? [] : Object.entries(STATUS_INPUT)
          return (
            <div key={field} className="panel"><h3>{spec.label}</h3><ul>
              {texts.map((t) => (
                <li key={t.text}><span>{t.text}<small>{plural(t.lines, 'linha', 'linhas')}</small></span>
                  <select aria-label={`${spec.label}: ${t.text}`} value={t.value} onChange={(e) => change({ values: { ...o.values, [field]: { ...o.values[field], [t.text]: e.target.value } } })}>
                    {t.value === 'CREATE' && <option value="CREATE">Criar “{t.text}”</option>}{choices.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                  </select></li>
              ))}
            </ul></div>
          )
        })}
      </div>
    </details>
  )
}

function Unknown({ preview: p, options: o, change }: { preview: Preview; options: Options; change: (part: Partial<Options>) => void }) {
  const can = useCan()
  const structure = useStructure()
  const set = (field: string, texts: string[], value: string) => change({ values: { ...o.values, [field]: { ...o.values[field], ...Object.fromEntries(texts.map((t) => [t, value])) } } })
  return (
    <section>
      <h2>2. Traduza o que não reconheci</h2>
      <p className="muted">As linhas com estes textos ficam de fora até você escolher a que eles correspondem.</p>
      <div className="structure">
        {Object.entries(p.unknown).map(([field, texts]) => {
          const spec = FIELDS.find((f) => f.field === field)!
          const choices: [string, string][] = spec.kind ? structure.data?.[spec.kind].map((i) => [i.id, i.name]) ?? [] : Object.entries(STATUS_INPUT)
          const create = spec.kind && can('ORG_MANAGE')
          return (
            <div key={field} className="panel">
              <h3>{spec.label}</h3>
              <ul>
                {texts.map((t) => (
                  <li key={t.text}><span>{t.text}<small>{plural(t.lines, 'linha', 'linhas')}</small></span>
                    <select aria-label={`${spec.label}: ${t.text}`} value="" onChange={(e) => set(field, [t.text], e.target.value)}>
                      <option value="">Escolha…</option>{create && <option value="CREATE">Criar “{t.text}”</option>}{choices.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                    </select></li>
                ))}
              </ul>
              {create && texts.length > 1 && <Button onClick={() => set(field, texts.map((t) => t.text), 'CREATE')}>Criar todos ({texts.length})</Button>}
            </div>
          )
        })}
      </div>
    </section>
  )
}

function Lines({ preview: p, decisions, revealed, decide }: { preview: Preview; decisions: Options['decisions']; revealed: Record<string, Record<string, string>>; decide: (line: number, d: Decision | null) => void }) {
  const clear = (line: number, label: string) => { const v = revealed[line]?.[label]; return v && formatValue(FIELDS.find((f) => f.label === label)!.type, v) }
  return (
    <div className="table-wrap">
      <table>
        <thead><tr><th>Linha</th><th>Pessoa</th><th>O que acontece</th><th>Detalhes</th></tr></thead>
        <tbody>
          {p.lines.map((l) => (
            <tr key={l.line}>
              <td>{l.line}</td>
              <td><b>{l.name ?? 'Sem nome'}</b><small>{l.externalId ?? 'Sem matrícula'}</small></td>
              <td><Status tone={l.outcome === 'FAILED' || l.outcome === 'PENDING' ? 'warn' : l.outcome === 'CREATE' || l.outcome === 'UPDATE' ? 'ok' : 'off'}>
                {{ FAILED: 'Não entra', PENDING: 'Decida', CREATE: 'Cadastra', UPDATE: 'Atualiza', UNCHANGED: 'Já está igual', SKIPPED: 'Ignora' }[l.outcome]}</Status></td>
              <td className="detail">
                {l.messages.map((m) => <p key={m} className="message">{m}</p>)}
                {l.outcome === 'PENDING' ? (
                  <div className="actions">
                    {l.candidates.map((c) => <Button key={c.id} onClick={() => decide(l.line, { action: 'LINK', employeeId: c.id })}>{returns(l) ? 'Está trabalhando, atualizar' : `É ${c.name}`}</Button>)}
                    {!returns(l) && !l.messages.some((m) => m.startsWith('Este CPF')) && <Button onClick={() => decide(l.line, { action: 'CREATE' })}>É outra pessoa</Button>}
                    <Button onClick={() => decide(l.line, { action: 'SKIP' })}>Ignorar linha</Button>
                  </div>
                ) : l.outcome !== 'FAILED' && l.cells.map((c, i) => <span key={c.label}>{i > 0 && ' · '}{c.label}: {l.outcome === 'UPDATE' && c.before && <>{show(c.before)} → </>}<b>{clear(l.line, c.label) ?? show(c.after)}</b></span>)}
                {decisions[l.line] ? <Button kind="quiet" onClick={() => decide(l.line, null)}>Desfazer escolha</Button>
                  : (l.outcome === 'CREATE' || l.outcome === 'UPDATE') && <Button kind="quiet" aria-label={`Ignorar a linha ${l.line}`} onClick={() => decide(l.line, { action: 'SKIP' })}>Ignorar</Button>}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function Result({ run }: { run: Run }) {
  const can = useCan()
  const left = run.failed + run.pending
  const issues = useApi<Issue[]>(`/imports/${run.id}/issues`, can('IMPORTS_RUN') && left > 0)
  const download = (list: Issue[]) => {
    // Aspas e apóstrofo impedem que o Excel execute um texto do arquivo como fórmula.
    const safe = (v: string | number | null) => { const t = String(v ?? ''); return `"${(/^[=+\-@\t\r]/.test(t) ? "'" : '') + t.replaceAll('"', '""')}"` }
    const text = [['Linha', 'Matrícula', 'Nome', 'Motivo'], ...list.map((i) => [i.line, i.externalId, i.name, i.messages.join(' ')])].map((r) => r.map(safe).join(';')).join('\r\n')
    saveFile(new Blob(['\uFEFF' + text], { type: 'text/csv;charset=utf-8' }), `pendencias-${run.fileName.replace(/\.\w+$/, '')}.csv`)
  }
  return (
    <>
      <Link className="back" to="/integracoes/importacoes">← Importações</Link>
      <PageHead title={run.fileName} lead={<><SourceTag id={run.sourceId} name={run.sourceName} /> Importado por {run.actor} em {formatDateTime(run.finishedAt!)}</>}>
        {can('PEOPLE_VIEW') && <Link className="btn" to={'/pessoas?absentFrom=' + run.sourceId}>Quem não veio no arquivo</Link>}
        {can('PEOPLE_VIEW') && <Link className="btn btn-primary" to={'/pessoas?importId=' + run.id}>Ver colaboradores</Link>}
      </PageHead>
      <dl className="result">
        {([['Novos', run.created], ['Atualizados', run.updated], ['Sem mudança', run.unchanged], ['Ignoradas', run.skipped], ['Não importadas', left]] as const).map(([t, n]) => <div key={t}><dt>{t}</dt><dd>{n.toLocaleString('pt-BR')}</dd></div>)}
      </dl>
      {left > 0 && can('IMPORTS_RUN') && (
        <section>
          <div className="page-head"><div><h2>O que não entrou</h2><p>Corrija no sistema de origem ou na planilha e envie o arquivo de novo. O que já entrou não se repete.</p></div>
            {issues.data && <Button onClick={() => download(issues.data!)}>Baixar lista</Button>}</div>
          <Loaded query={issues}>
            {(list) => (
              <div className="table-wrap"><table>
                <thead><tr><th>Linha</th><th>Matrícula</th><th>Nome</th><th>Motivo</th></tr></thead>
                <tbody>{list.map((i) => <tr key={i.line}><td>{i.line}</td><td>{i.externalId ?? '—'}</td><td>{i.name ?? '—'}</td><td>{i.messages.join(' ')}</td></tr>)}</tbody>
              </table></div>
            )}
          </Loaded>
        </section>
      )}
    </>
  )
}
