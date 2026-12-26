import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link } from 'react-router'
import { useAddress } from '../params'
import { api, download, useApi, useCan, useSave, useStructure, type StructureKind } from '../api'
import { BulkStatus, useBulk } from '../bulk'
import { PersonPicker } from './People'
import { ago, formatDate, formatDateTime, plural } from '../format'
import { Button, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, Status } from '../ui'

export interface DocumentCategory { id: string; name: string; restricted: boolean; required: boolean; perLink: boolean; retentionYears: number | null; active: boolean }
interface Doc {
  id: string; categoryId: string; category: string; restricted: boolean; title: string; expiresOn: string | null; expired: boolean; externalUrl: string | null; file: string | null; size: number | null
  versions: number; employeeId: string | null; employee: string | null; processId: string | null; process: string | null; author: string | null; updatedAt: string; canEdit: boolean
}
/** De quem é o documento: exatamente um dos três. */
type Owner = { employeeId: string } | { processId: string } | { candidateId: string }

export const useCategories = (enabled = true) => useApi<DocumentCategory[]>('/document-categories', enabled)
const PAGE = 50
const TYPES = '.pdf,.jpg,.jpeg,.png,.docx,.xlsx'
const size = (bytes: number) => (bytes < 1024 * 1024 ? `${Math.max(1, Math.round(bytes / 1024))} KB` : `${(bytes / 1024 / 1024).toLocaleString('pt-BR', { maximumFractionDigits: 1 })} MB`)
const Expiry = ({ d }: { d: Doc }) => d.expiresOn ? <span className={d.expired ? 'late' : ''}>{d.expired ? 'Venceu em ' : 'Vale até '}{formatDate(d.expiresOn)}</span> : null

function useDocumentActions() {
  const get = useSave((v: { id: string; version?: number }) => download(`/documents/${v.id}/file${v.version ? '?version=' + v.version : ''}`))
  const remove = useSave((id: string) => api('DELETE', '/documents/' + id), 'Documento excluído.')
  return { get, remove, error: get.error ?? remove.error }
}

function Open({ d, get }: { d: Doc; get: ReturnType<typeof useDocumentActions>['get'] }) {
  if (d.file) return <button type="button" className="as-link" disabled={get.isPending} onClick={() => get.mutate({ id: d.id })}>{d.title || d.category}</button>
  return <a href={d.externalUrl!} target="_blank" rel="noopener noreferrer">{d.title || d.category} <span className="sr">(abre em outro site)</span></a>
}

/** Quadro de documentos na página de uma pessoa, processo ou candidato. */
export function DocumentsPanel({ owner, of, canAdd, categoryName }: { owner: Owner; of?: string; canAdd: boolean; categoryName?: string }) {
  const [key, id] = Object.entries(owner)[0]!
  const filter = { employeeId: 'employee', processId: 'process', candidateId: 'candidate' }[key]
  const query = useApi<{ items: Doc[]; total: number }>(`/documents?${filter}=${id}`)
  const [adding, setAdding] = useState(false)
  const [editing, setEditing] = useState<Doc>()
  const actions = useDocumentActions()
  return (
    <section className="panel">
      <h2>Documentos</h2>
      <Loaded query={query}>
        {({ items, total }) => <>
          {items.length === 0 && <p className="muted">Nenhum documento.</p>}
          <ul className="history">
            {items.map((d) => (
              <li key={d.id}><p><Open d={d} get={actions.get} /></p>
                <small>{[d.title && d.category, d.restricted && 'restrito', d.size && size(d.size), d.versions > 1 && `${d.versions} versões`, ago(d.updatedAt)].filter(Boolean).join(' · ')}{d.expiresOn && <> · <Expiry d={d} /></>}</small>
                <Button kind="quiet" aria-label={`Detalhes de ${d.title || d.category}`} onClick={() => setEditing(d)}>Detalhes</Button></li>
            ))}
          </ul>
          {total > items.length && 'employeeId' in owner && <p><Link to={'/documentos?employee=' + id}>Ver todos os {total}</Link></p>}
        </>}
      </Loaded>
      <ErrorNote error={actions.error} />
      {canAdd && <Button onClick={() => setAdding(true)}>Anexar documento</Button>}
      {adding && <AddDocument owner={owner} of={of} categoryName={categoryName} onClose={() => setAdding(false)} />}
      {editing && <DocumentDialog doc={editing} onClose={() => setEditing(undefined)} />}
    </section>
  )
}

export function AddDocument({ owner, of, category, categoryName, onClose }: { owner: Owner; of?: string; category?: string; categoryName?: string; onClose: () => void }) {
  const categories = useCategories()
  const [external, setExternal] = useState(false)
  const [file, setFile] = useState<File>()
  const form = useForm({ defaultValues: { categoryId: category ?? '', title: '', expiresOn: '', externalUrl: '' } })
  const chosen = form.watch('categoryId') || categories.data?.find((c) => c.name === categoryName && c.active)?.id || ''
  const save = useSave((v: { title: string; expiresOn: string; externalUrl: string }) => {
    const body = new FormData()
    Object.entries({ ...owner, categoryId: chosen, title: v.title, expiresOn: v.expiresOn, externalUrl: external ? v.externalUrl : '' }).forEach(([k, x]) => x && body.set(k, x))
    if (!external && file) body.set('file', file)
    return api('POST', '/documents', body)
  }, 'Documento anexado.', onClose)
  return (
    <Dialog title={of ? `Anexar documento de ${of}` : 'Anexar documento'} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Select label="Categoria" required empty="Escolha…" options={categories.data?.filter((c) => c.active).map((c) => [c.id, c.name]) ?? []} value={chosen} {...form.register('categoryId')} />
        {external ? <Input label="Endereço do documento" type="url" required placeholder="https://" hint="O arquivo continua no outro sistema; aqui fica só o link." {...form.register('externalUrl')} />
          : <Field label="Arquivo" hint="PDF, JPG, PNG, Word ou Excel sem macros, até 10 MB. Fica guardado cifrado.">{(ids) => <input type="file" accept={TYPES} required onChange={(e) => setFile(e.target.files?.[0])} {...ids} />}</Field>}
        <label className="toggle"><input type="checkbox" checked={external} onChange={(e) => setExternal(e.target.checked)} />O documento está em outro sistema</label>
        <Input label="Título" maxLength={200} hint="Opcional. Não precisa do nome da pessoa: ele já aparece para quem pode ver." {...form.register('title')} />
        <Input label="Vale até" type="date" hint="Opcional, para documentos que vencem." {...form.register('expiresOn')} />
        <ErrorNote error={categories.error ?? save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Anexar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

interface Version { number: number; fileName: string; size: number; author: string | null; uploadedAt: string }

function DocumentDialog({ doc: d, onClose }: { doc: Doc; onClose: () => void }) {
  const categories = useCategories()
  const versions = useApi<Version[]>(`/documents/${d.id}/versions`, !!d.file)
  const actions = useDocumentActions()
  const form = useForm({ defaultValues: { categoryId: d.categoryId, title: d.title, expiresOn: d.expiresOn ?? '', externalUrl: d.externalUrl ?? '' } })
  const save = useSave((v: { categoryId: string; title: string; expiresOn: string; externalUrl: string }) => api('PUT', '/documents/' + d.id, { ...v, expiresOn: v.expiresOn || null, externalUrl: v.externalUrl || null }), 'Documento salvo.', onClose)
  const renew = useSave((file: File) => { const body = new FormData(); body.set('file', file); return api('POST', `/documents/${d.id}/versions`, body) }, 'Nova versão guardada.')
  return (
    <Dialog title={d.title || d.category} onClose={onClose}>
      {d.file && (
        <section>
          <Loaded query={versions}>{(list) => <ul className="history">{list.map((v) => (
            <li key={v.number}><p><button type="button" className="as-link" onClick={() => actions.get.mutate({ id: d.id, version: v.number })}>{v.fileName}</button></p>
              <small>Versão {v.number} · {size(v.size)} · {formatDateTime(v.uploadedAt)}{v.author && ` · ${v.author}`}</small></li>))}</ul>}</Loaded>
          {d.canEdit && <Field label="Enviar nova versão" hint="As anteriores continuam guardadas.">{(ids) => <input type="file" accept={TYPES} disabled={renew.isPending} onChange={(e) => { const file = e.target.files?.[0]; if (file) renew.mutate(file); e.target.value = '' }} {...ids} />}</Field>}
        </section>
      )}
      <ErrorNote error={renew.error ?? actions.error} />
      {d.canEdit ? (
        <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
          <Select label="Categoria" required options={categories.data?.filter((c) => c.active || c.id === d.categoryId).map((c) => [c.id, c.name]) ?? [[d.categoryId, d.category]]} value={form.watch('categoryId')} {...form.register('categoryId')} />
          {!d.file && <Input label="Endereço do documento" type="url" required {...form.register('externalUrl')} />}
          <Input label="Título" maxLength={200} {...form.register('title')} />
          <Input label="Vale até" type="date" {...form.register('expiresOn')} />
          <ErrorNote error={save.error} />
          <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button>
            <Button kind="danger" busy={actions.remove.isPending} onClick={() => confirm('Excluir o documento e todas as versões? Não dá para desfazer.') && actions.remove.mutate(d.id, { onSuccess: onClose })}>Excluir</Button></div>
        </form>
      ) : <dl className="sheet"><dt>Categoria</dt><dd>{d.category}</dd>{d.expiresOn && <><dt>Validade</dt><dd>{formatDate(d.expiresOn)}</dd></>}</dl>}
    </Dialog>
  )
}

interface Sheet { key: string; file: File; person?: { id: string; name: string } }

/** Um arquivo por pessoa. O número no nome do arquivo é procurado como matrícula; nome de pessoa nunca identifica ninguém. */
function ManyDocuments({ onClose }: { onClose: () => void }) {
  const categories = useCategories()
  const bulk = useBulk()
  const [category, setCategory] = useState('')
  const [sheets, setSheets] = useState<Sheet[]>([])
  const read = useSave(async (files: File[]) => {
    const next: Sheet[] = []
    for (const [i, file] of files.entries()) {
      const people = new Map<string, string>()
      for (const number of new Set(file.name.replace(/\.\w+$/, '').match(/[A-Za-z]*\d{3,}/g) ?? [])) {
        const { items } = await api<{ items: { id: string; fullName: string }[] }>('GET', '/people?q=' + encodeURIComponent(number))
        items.forEach((p) => people.set(p.id, p.fullName))
      }
      const [only] = people
      next.push({ key: `${i}:${file.name}:${file.size}`, file, person: only && people.size === 1 ? { id: only[0], name: only[1] } : undefined })
    }
    setSheets(next)
  })
  const ready = sheets.filter((s) => s.person)
  const send = async () => {
    const result = await bulk.run(ready.map((s) => ({ id: s.key, name: s.file.name })), async (t) => {
      const sheet = sheets.find((s) => s.key === t.id)!, body = new FormData()
      body.set('employeeId', sheet.person!.id); body.set('categoryId', category); body.set('file', sheet.file)
      await api('POST', '/documents', body)
      setSheets((old) => old.filter((s) => s.key !== t.id))
    })
    if (result && result.failed.length === 0 && !result.stopped && ready.length === sheets.length) onClose()
  }
  return (
    <Dialog title="Anexar vários documentos" onClose={() => { if (!bulk.busy) onClose() }}>
      <form onSubmit={(e) => { e.preventDefault(); void send() }}>
        <Select label="Categoria" required empty="Escolha…" hint="Todos os arquivos ficam nesta categoria." options={categories.data?.filter((c) => c.active).map((c) => [c.id, c.name]) ?? []} value={category} onChange={(e) => setCategory(e.target.value)} />
        <Field label="Arquivos" hint="Até 50 por vez. Com a matrícula no nome do arquivo, como “1023 contrato.pdf”, a pessoa é encontrada sozinha; confira antes de anexar.">{(ids) => <input type="file" multiple accept={TYPES} disabled={bulk.busy || read.isPending} onChange={(e) => read.mutate([...e.target.files ?? []].slice(0, 50))} {...ids} />}</Field>
        {read.isPending && <p role="status">Procurando as pessoas…</p>}
        {sheets.length > 0 && <ul className="history">{sheets.map((s) => (
          <li key={s.key}><p><b>{s.file.name}</b> <small>{size(s.file.size)}</small></p><PersonPicker label="De" value={s.person} onChange={(person) => setSheets((old) => old.map((x) => (x.key === s.key ? { ...x, person } : x)))} /></li>))}</ul>}
        <ErrorNote error={categories.error ?? read.error} />
        <BulkStatus bulk={bulk} />
        <div className="form-actions"><Button type="submit" kind="primary" disabled={ready.length === 0 || read.isPending} busy={bulk.busy}>{ready.length === 0 ? 'Anexar' : `Anexar ${plural(ready.length, 'arquivo', 'arquivos')}`}</Button><Button kind="quiet" disabled={bulk.busy} onClick={onClose}>Fechar</Button></div>
        {sheets.length > ready.length && ready.length > 0 && <p className="field-hint">{plural(sheets.length - ready.length, 'arquivo sem pessoa fica', 'arquivos sem pessoa ficam')} de fora.</p>}
      </form>
    </Dialog>
  )
}

const STATE: [string, string][] = [['all', 'Todos'], ['expired', 'Vencidos'], ['expiring', 'Vencem em 30 dias']]

export function Documents() {
  const can = useCan()
  const [many, setMany] = useState(false)
  const [params, setParams] = useAddress()
  const categories = useCategories()
  const actions = useDocumentActions()
  const [editing, setEditing] = useState<Doc>()
  const set = (name: string, value: string) => setParams((p) => { if (value) p.set(name, value); else p.delete(name); if (name !== 'page') p.delete('page'); return p }, { replace: true })
  const page = Number(params.get('page') ?? 0)
  const query = useApi<{ items: Doc[]; total: number }>('/documents?' + params)
  return (
    <>
      <PageHead title="Documentos" lead="Para anexar, abra a pessoa ou o processo. Cada arquivo baixado fica registrado na auditoria.">{can('PEOPLE_VIEW') && (can('DOCUMENTS_ATTACH') || can('DOCUMENTS_MANAGE')) && <Button onClick={() => setMany(true)}>Anexar vários</Button>}</PageHead>
      {many && <ManyDocuments onClose={() => setMany(false)} />}
      <div className="filters">
        <Select label="Mostrar" options={STATE} value={params.get('state') ?? 'all'} onChange={(e) => set('state', e.target.value === 'all' ? '' : e.target.value)} />
        <Select label="Categoria" empty="Todas" options={categories.data?.map((c) => [c.id, c.name]) ?? []} value={params.get('category') ?? ''} onChange={(e) => set('category', e.target.value)} />
        {(params.get('department') || params.get('unit')) && <Button onClick={() => setParams((p) => { ['department', 'unit', 'page'].forEach((k) => p.delete(k)); return p })}>Só do departamento ou da unidade escolhida ×</Button>}
        {params.get('employee') && <Button onClick={() => set('employee', '')}>Só de uma pessoa ×</Button>}
      </div>
      <ErrorNote error={actions.error} />
      <Loaded query={query}>
        {({ items, total }) => total === 0 ? <Empty title="Nenhum documento aqui" /> : <>
          <p className="count">{plural(total, 'documento', 'documentos')}</p>
          <div className="table-wrap"><table>
            <thead><tr><th>Documento</th><th>Categoria</th><th>De</th><th>Validade</th><th>Atualizado</th><th><span className="sr">Ações</span></th></tr></thead>
            <tbody>{items.map((d) => (
              <tr key={d.id}><td><Open d={d} get={actions.get} />{d.versions > 1 && <small>{d.versions} versões</small>}</td><td>{d.category}{d.restricted && <small>Restrito</small>}</td>
                <td>{d.employeeId && d.employee ? <Link to={'/pessoas/' + d.employeeId}>{d.employee}</Link> : d.processId ? <Link to={'/processos/' + d.processId}>{d.process}</Link> : '—'}</td>
                <td><Expiry d={d} />{!d.expiresOn && '—'}</td><td title={formatDateTime(d.updatedAt)}>{ago(d.updatedAt)}</td>
                <td className="row-actions"><Button kind="quiet" aria-label={`Detalhes de ${d.title || d.category}`} onClick={() => setEditing(d)}>Detalhes</Button></td></tr>))}</tbody>
          </table></div>
          <Pager page={page} total={total} onPage={(n) => set('page', n ? String(n) : '')} />
        </>}
      </Loaded>
      {editing && <DocumentDialog doc={editing} onClose={() => setEditing(undefined)} />}
    </>
  )
}

const Pager = ({ page, total, onPage }: { page: number; total: number; onPage: (n: number) => void }) => total <= PAGE ? null : (
  <nav className="pager" aria-label="Páginas"><Button disabled={page === 0} onClick={() => onPage(page - 1)}>Anterior</Button><span>{page + 1} de {Math.ceil(total / PAGE)}</span><Button disabled={(page + 1) * PAGE >= total} onClick={() => onPage(page + 1)}>Próxima</Button></nav>
)

interface MissingRow { employeeId: string; employee: string; department: string | null; categoryId: string; category: string }

export function MissingDocuments() {
  const can = useCan()
  const [params, setParams] = useAddress()
  const structure = useStructure()
  const categories = useCategories()
  const [adding, setAdding] = useState<MissingRow>()
  const set = (name: string, value: string) => setParams((p) => { if (value) p.set(name, value); else p.delete(name); if (name !== 'page') p.delete('page'); return p }, { replace: true })
  const options = (kind: StructureKind): [string, string][] => structure.data?.[kind].map((i) => [i.id, i.name]) ?? []
  const required = categories.data?.filter((c) => c.required && c.active) ?? []
  return (
    <>
      <PageHead title="Documentos que faltam" lead="Quem está no quadro e não tem, dentro da validade, um documento de categoria obrigatória." />
      <div className="filters">
        <Select label="Categoria" empty="Todas" options={required.map((c) => [c.id, c.name])} value={params.get('category') ?? ''} onChange={(e) => set('category', e.target.value)} />
        <Select label="Departamento" empty="Todos" options={options('DEPARTMENTS')} value={params.get('department') ?? ''} onChange={(e) => set('department', e.target.value)} />
        <Select label="Unidade" empty="Todas" options={options('UNITS')} value={params.get('unit') ?? ''} onChange={(e) => set('unit', e.target.value)} />
      </div>
      <Loaded query={useApi<{ items: MissingRow[]; total: number; hidden: number }>('/documents/missing?' + params)}>
        {({ items, total, hidden }) => <>{hidden > 0 && <p className="note">{hidden === 1 ? 'Uma categoria obrigatória é restrita' : `${hidden} categorias obrigatórias são restritas`} e o seu perfil não vê. O que falta nela{hidden > 1 && 's'} não aparece aqui.</p>}{total === 0 ? <Empty title={categories.data && required.length === 0 && !hidden ? 'Nenhuma categoria é obrigatória' : hidden ? 'Não falta nada do que você pode ver' : 'Não falta nada'}>{categories.data && required.length === 0 && can('DOCUMENTS_MANAGE') && <Link to="/documentos/categorias">Escolher as obrigatórias</Link>}</Empty> : <>
          <p className="count">{plural(total, 'pendência', 'pendências')}</p>
          <div className="table-wrap"><table>
            <thead><tr><th>Colaborador</th><th>Departamento</th><th>Falta</th><th><span className="sr">Ações</span></th></tr></thead>
            <tbody>{items.map((m) => <tr key={m.employeeId + m.categoryId}><td><Link to={'/pessoas/' + m.employeeId}>{m.employee}</Link></td><td>{m.department ?? '—'}</td><td>{m.category}</td>
              <td className="row-actions">{(can('DOCUMENTS_ATTACH') || can('DOCUMENTS_MANAGE')) && <Button kind="quiet" aria-label={`Anexar ${m.category} de ${m.employee}`} onClick={() => setAdding(m)}>Anexar</Button>}</td></tr>)}</tbody>
          </table></div>
          <Pager page={Number(params.get('page') ?? 0)} total={total} onPage={(n) => set('page', n ? String(n) : '')} />
        </>}</>}
      </Loaded>
      {adding && <AddDocument owner={{ employeeId: adding.employeeId }} of={adding.employee} category={adding.categoryId} onClose={() => setAdding(undefined)} />}
    </>
  )
}

export function DocumentCategories() {
  const [editing, setEditing] = useState<DocumentCategory | 'new'>()
  return (
    <>
      <PageHead title="Categorias de documentos"><Button kind="primary" onClick={() => setEditing('new')}>Nova categoria</Button></PageHead>
      <Loaded query={useCategories()}>
        {(list) => <div className="table-wrap"><table>
          <thead><tr><th>Categoria</th><th>Quem vê</th><th>Obrigatória</th><th>Guarda após a saída</th><th>Situação</th><th><span className="sr">Ações</span></th></tr></thead>
          <tbody>{list.map((c) => <tr key={c.id}><td><b>{c.name}</b></td><td>{c.restricted ? 'Só quem vê documentos restritos' : 'Quem vê documentos'}</td><td>{c.required ? 'Sim' : 'Não'}</td>
            <td>{c.retentionYears === null ? 'Prazo da empresa' : plural(c.retentionYears, 'ano', 'anos')}</td><td><Status tone={c.active ? 'ok' : 'off'}>{c.active ? 'Em uso' : 'Desativada'}</Status></td>
            <td className="row-actions"><Button kind="quiet" aria-label={`Editar ${c.name}`} onClick={() => setEditing(c)}>Editar</Button></td></tr>)}</tbody>
        </table></div>}
      </Loaded>
      {editing && <CategoryForm category={editing === 'new' ? undefined : editing} onClose={() => setEditing(undefined)} />}
    </>
  )
}

function CategoryForm({ category: c, onClose }: { category?: DocumentCategory; onClose: () => void }) {
  const form = useForm({ defaultValues: { name: c?.name ?? '', restricted: c?.restricted ?? false, required: c?.required ?? false, perLink: c?.perLink ?? false, retentionYears: c?.retentionYears?.toString() ?? '', active: c?.active ?? true } })
  const save = useSave((v: { name: string; restricted: boolean; required: boolean; perLink: boolean; retentionYears: string; active: boolean }) =>
    api(c ? 'PUT' : 'POST', '/document-categories' + (c ? '/' + c.id : ''), { ...v, retentionYears: v.retentionYears === '' ? null : Number(v.retentionYears) }), 'Categoria salva.', onClose)
  return (
    <Dialog title={c ? 'Editar categoria' : 'Nova categoria'} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Input label="Nome" required maxLength={80} {...form.register('name')} />
        <label className="toggle"><input type="checkbox" {...form.register('restricted')} />Restrita, como atestados e exames</label>
        <label className="toggle"><input type="checkbox" {...form.register('required')} />Obrigatória para todo o quadro</label>
        <label className="toggle"><input type="checkbox" {...form.register('perLink')} />Pedir de novo a quem volta à empresa, como o contrato</label>
        <Input label="Anos de guarda após a saída" type="number" min={0} max={100} hint="Em branco, vale o prazo da empresa. O maior prazo entre os documentos segura o cadastro." {...form.register('retentionYears')} />
        <label className="toggle"><input type="checkbox" {...form.register('active')} />Em uso</label>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}
