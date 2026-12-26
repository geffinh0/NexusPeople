import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link } from 'react-router'
import { api, saveFile, useApi, useCan, useSave } from '../api'
import { formatDate, formatDateTime, plural, today } from '../format'
import { Button, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, Status, toast } from '../ui'
import { PersonPicker } from './People'

interface Request { id: string; kind: string; employeeId: string | null; employee: string | null; requester: string; description: string; receivedOn: string; dueOn: string; status: 'OPEN' | 'DONE' | 'REFUSED'; answer: string; author: string | null }
interface Expired { id: string; name: string; endedOn: string; expiresOn: string; waiting: boolean }
interface Erasure { id: string; kind: 'PEOPLE' | 'CANDIDATES'; count: number; names: string[]; status: 'OPEN' | 'DONE' | 'REFUSED'; note: string; requester: string | null; requestedAt: string; decider: string | null; decidedAt: string | null; own: boolean }

const KIND: Record<string, string> = {
  CONFIRMATION: 'Confirmar se há dados', ACCESS: 'Acessar os dados', CORRECTION: 'Corrigir dados', DELETION: 'Eliminar dados', PORTABILITY: 'Levar os dados (portabilidade)',
  SHARING: 'Saber com quem foram compartilhados', OBJECTION: 'Opor-se a um uso',
}
const STATE = { OPEN: 'Em aberto', DONE: 'Atendido', REFUSED: 'Negado' }

export function Privacy() {
  const [editing, setEditing] = useState<Request | 'new'>()
  const [exporting, setExporting] = useState(false)
  const [candidate, setCandidate] = useState(false)
  const can = useCan(), manages = can('PRIVACY_MANAGE')
  return (
    <>
      <PageHead title="Privacidade" lead="Pedidos de titulares pela LGPD e dados que já passaram do prazo de guarda.">
        {manages && can('PEOPLE_SENSITIVE') && can('PEOPLE_VIEW') && <Button onClick={() => setExporting(true)}>Baixar dados de uma pessoa</Button>}
        {manages && <><Button onClick={() => setCandidate(true)}>Baixar dados de um candidato</Button>
        <Button kind="primary" onClick={() => setEditing('new')}>Registrar pedido</Button></>}
      </PageHead>
      <section className="stage">
        <h2>Pedidos</h2>
        <Loaded query={useApi<Request[]>('/privacy/requests')}>
          {(list) => list.length === 0 ? <Empty title="Nenhum pedido registrado" /> : (
            <div className="table-wrap"><table>
              <thead><tr><th>Pedido</th><th>De</th><th>Recebido</th><th>Responder até</th><th>Situação</th><th><span className="sr">Ações</span></th></tr></thead>
              <tbody>{list.map((r) => <tr key={r.id}><td>{KIND[r.kind]}</td><td>{r.employeeId ? <Link to={'/pessoas/' + r.employeeId}>{r.employee}</Link> : r.requester}</td><td>{formatDate(r.receivedOn)}</td>
                <td className={r.status === 'OPEN' && r.dueOn < today() ? 'late' : ''}>{formatDate(r.dueOn)}</td><td><Status tone={r.status === 'OPEN' ? 'warn' : r.status === 'DONE' ? 'ok' : 'off'}>{STATE[r.status]}</Status></td>
                <td className="row-actions"><Button kind="quiet" onClick={() => setEditing(r)}>Abrir</Button></td></tr>)}</tbody>
            </table></div>
          )}
        </Loaded>
      </section>
      <Erasures />
      <RetentionLists />
      {editing && <RequestForm request={editing === 'new' ? undefined : editing} onClose={() => setEditing(undefined)} />}
      {exporting && <ExportDialog onClose={() => setExporting(false)} />}
      {candidate && <CandidateExport onClose={() => setCandidate(false)} />}
    </>
  )
}

function RequestForm({ request: r, onClose }: { request?: Request; onClose: () => void }) {
  const [person, setPerson] = useState(r?.employeeId ? { id: r.employeeId, name: r.employee! } : undefined)
  const can = useCan()
  const [outside, setOutside] = useState(!!r && !r.employeeId)
  const form = useForm({ defaultValues: { kind: r?.kind ?? 'ACCESS', requester: r?.requester ?? '', description: r?.description ?? '', receivedOn: r?.receivedOn ?? today(), status: r?.status ?? 'OPEN', answer: r?.answer ?? '' } })
  const save = useSave((v: { kind: string; requester: string; description: string; receivedOn: string; status: string; answer: string }) =>
    api(r ? 'PUT' : 'POST', '/privacy/requests' + (r ? '/' + r.id : ''), { ...v, employeeId: outside ? null : person?.id ?? null }), 'Pedido salvo.', onClose)
  return (
    <Dialog title={r ? 'Pedido de titular' : 'Registrar pedido'} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Select label="O que foi pedido" options={Object.entries(KIND)} value={form.watch('kind')} {...form.register('kind')} />
        {outside ? <Input label="Quem pediu" required maxLength={200} {...form.register('requester')} /> : <PersonPicker label="Quem pediu" value={person} onChange={setPerson} />}
        <label className="toggle"><input type="checkbox" checked={outside} onChange={(e) => setOutside(e.target.checked)} />Não está em Pessoas, como um candidato</label>
        <Input label="Recebido em" type="date" required max={today()} hint="A resposta completa tem prazo de 15 dias a partir desta data." {...form.register('receivedOn')} />
        <Field label="Detalhes">{(ids) => <textarea rows={3} maxLength={5000} {...form.register('description')} {...ids} />}</Field>
        <Select label="Situação" options={Object.entries(STATE)} value={form.watch('status')} {...form.register('status')} />
        {form.watch('status') !== 'OPEN' && <Field label="O que foi respondido">{(ids) => <textarea rows={3} required maxLength={5000} {...form.register('answer')} {...ids} />}</Field>}
        {r?.author && <p className="muted">Registrado por {r.author}.</p>}
        <ErrorNote error={save.error} />
        <div className="form-actions">{can('PRIVACY_MANAGE') && <Button type="submit" kind="primary" busy={save.isPending} disabled={!outside && !person}>Salvar</Button>}<Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

function ExportDialog({ onClose }: { onClose: () => void }) {
  const [person, setPerson] = useState<{ id: string; name: string }>()
  const [format, setFormat] = useState('html')
  const save = useSave(async () => deliver(await api('POST', `/privacy/people/${person!.id}/export`), format), 'Arquivo gerado.', onClose)
  return (
    <Dialog title="Baixar dados de uma pessoa" onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <PersonPicker value={person} onChange={setPerson} />
        <Format value={format} onChange={setFormat} />
        <p className="note">O arquivo traz tudo o que a plataforma guarda sobre a pessoa, inclusive CPF e salário. Confirme a identidade de quem pediu antes de enviar. A geração fica na auditoria.</p>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" disabled={!person} busy={save.isPending}>Baixar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

const Format = ({ value, onChange }: { value: string; onChange: (v: string) => void }) => (
  <Select label="Formato" options={[['html', 'Para ler e imprimir'], ['json', 'Para levar a outro sistema']]} value={value} onChange={(e) => onChange(e.target.value)} />
)

function deliver(data: unknown, format: string) {
  if (format === 'json') return saveFile(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }), 'dados-pessoais.json')
  const safe = (v: unknown) => String(v ?? '—').replace(/^(\d{4})-(\d\d)-(\d\d)(?:[T ](\d\d:\d\d).*)?$/, (_, y, m, d, t) => `${d}/${m}/${y}${t ? ' ' + t : ''}`).replace(/[&<>"]/g, (c) => `&#${c.charCodeAt(0)};`)
  const label = (k: string) => safe(k.replace(/^./, (c) => c.toUpperCase()))
  const show = (v: unknown): string => Array.isArray(v)
    ? v.length === 0 ? '<p>Nada registrado.</p>' : v.map(show).join('')
    : v && typeof v === 'object' ? `<dl>${Object.entries(v).filter(([, x]) => x !== null && x !== '').map(([k, x]) => `<dt>${label(k)}</dt><dd>${typeof x === 'object' ? show(x) : safe(x)}</dd>`).join('')}</dl>` : `<p>${safe(v)}</p>`
  const body = Object.entries(data as Record<string, unknown>).map(([k, v]) => `<section><h2>${label(k)}</h2>${show(v)}</section>`).join('')
  saveFile(new Blob([`<!doctype html><html lang="pt-BR"><meta charset="utf-8"><title>Dados pessoais</title><style>body{font:15px/1.5 system-ui,sans-serif;max-width:760px;margin:40px auto;padding:0 20px;color:#142726}h2{font-size:18px;margin:32px 0 8px}dl{display:grid;grid-template-columns:200px 1fr;gap:4px 16px;border-top:1px solid #d5dfdc;padding:12px 0;margin:0;break-inside:avoid}dt{color:#4d6260}dd{margin:0;white-space:pre-wrap;overflow-wrap:anywhere}</style><h1>Dados pessoais</h1><p>Tudo o que a plataforma guarda sobre esta pessoa.</p>${body}</html>`], { type: 'text/html' }), 'dados-pessoais.html')
}

interface Found { id: string; name: string; vacancy: string; receivedOn: string }

function CandidateExport({ onClose }: { onClose: () => void }) {
  const [text, setText] = useState('')
  const [chosen, setChosen] = useState('')
  const [format, setFormat] = useState('html')
  const found = useApi<Found[]>('/privacy/candidates?q=' + encodeURIComponent(text), text.trim().length > 1)
  const save = useSave(async () => deliver(await api('POST', `/privacy/candidates/${chosen}/export`), format), 'Arquivo gerado.', onClose)
  return (
    <Dialog title="Baixar dados de um candidato" onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <Input label="Nome ou e-mail" type="search" value={text} onChange={(e) => { setText(e.target.value); setChosen('') }} />
        {found.data && (found.data.length === 0 ? <p className="muted">Ninguém encontrado. Quem foi contratado está em Baixar dados de uma pessoa.</p>
          : <Select label="Candidatura" required empty="Escolha…" options={found.data.map((c) => [c.id, `${c.name}, ${c.vacancy}, ${formatDate(c.receivedOn)}`])} value={chosen} onChange={(e) => setChosen(e.target.value)} />)}
        <Format value={format} onChange={setFormat} />
        <p className="note">Confirme a identidade de quem pediu antes de enviar. A geração fica na auditoria.</p>
        <ErrorNote error={found.error ?? save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" disabled={!chosen} busy={save.isPending}>Baixar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

function RetentionLists() {
  return (
    <Loaded query={useApi<{ people: Expired[]; totalPeople: number; candidates: Expired[]; totalCandidates: number }>('/privacy/retention')}>
      {(r) => <>
        <ExpiredList title="Desligados fora do prazo de guarda" list={r.people} total={r.totalPeople} path="/privacy/people/anonymize" verb="Anonimizar" done="Cadastros anonimizados."
          note="Anonimizar apaga nome, CPF, contatos, documentos e demais dados pessoais. O nome completo, o CPF e os contatos também saem de tarefas, conversas e outros textos. Situação, datas e lotação ficam, sem nome, para os números não mudarem."
          warn={(n) => `Anonimizar ${plural(n, 'cadastro', 'cadastros')}? Não dá para desfazer.\n\nApelidos e nomes incompletos escritos em textos livres, e cópias de segurança antigas, não são alcançados.\n\nSe uma fonte ainda enviar a pessoa, ela volta como um cadastro novo.`} link />
        <ExpiredList title="Candidatos fora do prazo de guarda" list={r.candidates} total={r.totalCandidates} path="/privacy/candidates/delete" verb="Excluir" done="Candidatos excluídos."
          note="Excluir apaga os dados, a conversa e os arquivos." warn={(n) => `Excluir ${plural(n, 'candidato', 'candidatos')}? Não dá para desfazer.`} />
      </>}
    </Loaded>
  )
}

function ExpiredList({ title, list, total, path, verb, done, note, warn, link }: { title: string; list: Expired[]; total: number; path: string; verb: string; done: string; note: string; warn: (n: number) => string; link?: boolean }) {
  const [picked, setPicked] = useState<string[]>([])
  const can = useCan()('PRIVACY_MANAGE'), free = list.filter((x) => !x.waiting)
  const chosen = picked.filter((id) => free.some((x) => x.id === id))
  const save = useSave((ids: string[]) => api<{ waiting: boolean }>('POST', path, { ids }), undefined, (r) => { setPicked([]); toast(r.waiting ? 'Pedido registrado. Falta outra pessoa confirmar.' : done) })
  return (
    <section className="stage">
      <h2>{title}</h2>
      {total === 0 ? <p className="calm">Ninguém no momento.</p> : <>
        <p className="muted">{note}{total > list.length && ` Mostrando ${list.length} de ${total}.`}</p>
        <div className="table-wrap"><table>
          <thead><tr><th><label className="toggle"><input type="checkbox" disabled={!can || free.length === 0} checked={free.length > 0 && chosen.length === free.length} onChange={(e) => setPicked(e.target.checked ? free.map((x) => x.id) : [])} />Nome</label></th><th>Saída</th><th>Prazo terminou</th></tr></thead>
          <tbody>{list.map((x) => <tr key={x.id}><td><label className="toggle"><input type="checkbox" disabled={!can || x.waiting} checked={chosen.includes(x.id)} onChange={(e) => setPicked(e.target.checked ? [...chosen, x.id] : chosen.filter((id) => id !== x.id))} />{x.name}</label>{link && <small><Link to={'/pessoas/' + x.id}>Abrir cadastro</Link></small>}</td>
            <td>{formatDate(x.endedOn)}</td><td>{formatDate(x.expiresOn)}{x.waiting && <small>Aguardando confirmação</small>}</td></tr>)}</tbody>
        </table></div>
        <ErrorNote error={save.error} />
        {can && <p><Button kind="danger" disabled={chosen.length === 0} busy={save.isPending} onClick={() => confirm(warn(chosen.length)) && save.mutate(chosen)}>{verb} {chosen.length > 0 && chosen.length}</Button></p>}
      </>}
    </section>
  )
}

/** Pedidos de eliminação: quem pede não confirma. */
function Erasures() {
  const can = useCan()
  const [refusing, setRefusing] = useState<Erasure>()
  const [note, setNote] = useState('')
  const decide = useSave(({ id, ...body }: { id: string; approved: boolean; note?: string }) => api('POST', '/privacy/erasures/' + id, body), 'Decisão registrada.', () => { setRefusing(undefined); setNote('') })
  const query = useApi<Erasure[]>('/privacy/erasures')
  if (!query.data?.length) return null
  const what = (q: Erasure) => q.kind === 'PEOPLE' ? plural(q.count, 'cadastro para anonimizar', 'cadastros para anonimizar') : plural(q.count, 'candidato para excluir', 'candidatos para excluir')
  const open = query.data.filter((q) => q.status === 'OPEN'), past = query.data.filter((q) => q.status !== 'OPEN')
  return (
    <section className="stage">
      <h2>Eliminações</h2>
      {open.map((q) => (
        <article key={q.id} className="panel">
          <p><b>{what(q)}</b>, a pedido de {q.requester ?? 'alguém que saiu'} em {formatDateTime(q.requestedAt)}</p>
          <p className="prose">{q.names.join(', ')}</p>
          {q.own && <p className="note">O pedido é seu: outra pessoa precisa confirmar.</p>}
          <div className="actions">
            {!q.own && can('PRIVACY_ERASE') && <Button kind="danger" busy={decide.isPending} onClick={() => confirm(`Confirmar: ${what(q)}? Não dá para desfazer.`) && decide.mutate({ id: q.id, approved: true })}>Confirmar eliminação</Button>}
            {q.own ? <Button kind="quiet" busy={decide.isPending} onClick={() => decide.mutate({ id: q.id, approved: false })}>Desistir</Button> : can('PRIVACY_ERASE') && <Button kind="quiet" onClick={() => setRefusing(q)}>Recusar</Button>}
          </div>
        </article>
      ))}
      {!refusing && <ErrorNote error={decide.error} />}
      {past.length > 0 && <details><summary>{plural(past.length, 'eliminação anterior', 'eliminações anteriores')}</summary>
        <ul className="history">{past.map((q) => <li key={q.id}><p>{what(q)}: {q.status === 'DONE' ? 'confirmada' : 'não confirmada'} por {q.decider ?? 'alguém que saiu'}. Pedido de {q.requester ?? 'alguém que saiu'}.</p>{q.note && <p className="prose">{q.note}</p>}<small>{formatDateTime(q.decidedAt!)}</small></li>)}</ul></details>}
      {refusing && (
        <Dialog title="Recusar eliminação" onClose={() => setRefusing(undefined)}>
          <form onSubmit={(e) => { e.preventDefault(); decide.mutate({ id: refusing.id, approved: false, note }) }}>
            <Field label="Motivo">{(ids) => <textarea rows={3} required maxLength={1000} value={note} onChange={(e) => setNote(e.target.value)} {...ids} />}</Field>
            <ErrorNote error={decide.error} />
            <div className="form-actions"><Button type="submit" kind="danger" busy={decide.isPending}>Recusar</Button><Button kind="quiet" onClick={() => setRefusing(undefined)}>Cancelar</Button></div>
          </form>
        </Dialog>
      )}
    </section>
  )
}
