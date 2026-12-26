import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link } from 'react-router'
import { api, saveFile, useApi, useCan, useSave } from '../api'
import { formatDate, plural, today } from '../format'
import { Button, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, Status } from '../ui'
import { PersonPicker } from './People'

interface Request { id: string; kind: string; employeeId: string | null; employee: string | null; requester: string; description: string; receivedOn: string; dueOn: string; status: 'OPEN' | 'DONE' | 'REFUSED'; answer: string; author: string | null }
interface Expired { id: string; name: string; endedOn: string; expiresOn: string }

const KIND: Record<string, string> = {
  CONFIRMATION: 'Confirmar se há dados', ACCESS: 'Acessar os dados', CORRECTION: 'Corrigir dados', DELETION: 'Eliminar dados', PORTABILITY: 'Levar os dados (portabilidade)',
  SHARING: 'Saber com quem foram compartilhados', OBJECTION: 'Opor-se a um uso',
}
const STATE = { OPEN: 'Em aberto', DONE: 'Atendido', REFUSED: 'Negado' }

export function Privacy() {
  const [editing, setEditing] = useState<Request | 'new'>()
  const [exporting, setExporting] = useState(false)
  const can = useCan()
  return (
    <>
      <PageHead title="Privacidade" lead="Pedidos de titulares pela LGPD e dados que já passaram do prazo de guarda.">
        {can('PEOPLE_SENSITIVE') && can('PEOPLE_VIEW') && <Button onClick={() => setExporting(true)}>Baixar dados de uma pessoa</Button>}
        <Button kind="primary" onClick={() => setEditing('new')}>Registrar pedido</Button>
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
      <RetentionLists />
      {editing && <RequestForm request={editing === 'new' ? undefined : editing} onClose={() => setEditing(undefined)} />}
      {exporting && <ExportDialog onClose={() => setExporting(false)} />}
    </>
  )
}

function RequestForm({ request: r, onClose }: { request?: Request; onClose: () => void }) {
  const [person, setPerson] = useState(r?.employeeId ? { id: r.employeeId, name: r.employee! } : undefined)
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
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending} disabled={!outside && !person}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

function ExportDialog({ onClose }: { onClose: () => void }) {
  const [person, setPerson] = useState<{ id: string; name: string }>()
  const save = useSave(async () => saveFile(new Blob([JSON.stringify(await api('POST', `/privacy/people/${person!.id}/export`), null, 2)], { type: 'application/json' }), 'dados-pessoais.json'), 'Arquivo gerado.', onClose)
  return (
    <Dialog title="Baixar dados de uma pessoa" onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <PersonPicker value={person} onChange={setPerson} />
        <p className="note">O arquivo traz tudo o que a plataforma guarda sobre a pessoa, inclusive CPF e salário. Confirme a identidade de quem pediu antes de enviar. A geração fica na auditoria.</p>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" disabled={!person} busy={save.isPending}>Baixar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

function RetentionLists() {
  return (
    <Loaded query={useApi<{ people: Expired[]; totalPeople: number; candidates: Expired[]; totalCandidates: number }>('/privacy/retention')}>
      {(r) => <>
        <ExpiredList title="Desligados fora do prazo de guarda" list={r.people} total={r.totalPeople} path="/privacy/people/anonymize" verb="Anonimizar" done="Cadastros anonimizados."
          note="Anonimizar apaga nome, CPF, contatos, documentos e demais dados pessoais. Situação, datas e lotação ficam, sem nome, para os números não mudarem."
          warn={(n) => `Anonimizar ${plural(n, 'cadastro', 'cadastros')}? Não dá para desfazer. Se uma fonte ainda enviar a pessoa, ela volta como um cadastro novo.`} link />
        <ExpiredList title="Candidatos fora do prazo de guarda" list={r.candidates} total={r.totalCandidates} path="/privacy/candidates/delete" verb="Excluir" done="Candidatos excluídos."
          note="Excluir apaga os dados, a conversa e os arquivos." warn={(n) => `Excluir ${plural(n, 'candidato', 'candidatos')}? Não dá para desfazer.`} />
      </>}
    </Loaded>
  )
}

function ExpiredList({ title, list, total, path, verb, done, note, warn, link }: { title: string; list: Expired[]; total: number; path: string; verb: string; done: string; note: string; warn: (n: number) => string; link?: boolean }) {
  const [picked, setPicked] = useState<string[]>([])
  const chosen = picked.filter((id) => list.some((x) => x.id === id))
  const save = useSave((ids: string[]) => api('POST', path, { ids }), done, () => setPicked([]))
  return (
    <section className="stage">
      <h2>{title}</h2>
      {total === 0 ? <p className="calm">Ninguém no momento.</p> : <>
        <p className="muted">{note}{total > list.length && ` Mostrando ${list.length} de ${total}.`}</p>
        <div className="table-wrap"><table>
          <thead><tr><th><label className="toggle"><input type="checkbox" checked={chosen.length === list.length} onChange={(e) => setPicked(e.target.checked ? list.map((x) => x.id) : [])} />Nome</label></th><th>Saída</th><th>Prazo terminou</th></tr></thead>
          <tbody>{list.map((x) => <tr key={x.id}><td><label className="toggle"><input type="checkbox" checked={chosen.includes(x.id)} onChange={(e) => setPicked(e.target.checked ? [...chosen, x.id] : chosen.filter((id) => id !== x.id))} />{x.name}</label>{link && <small><Link to={'/pessoas/' + x.id}>Abrir cadastro</Link></small>}</td>
            <td>{formatDate(x.endedOn)}</td><td>{formatDate(x.expiresOn)}</td></tr>)}</tbody>
        </table></div>
        <ErrorNote error={save.error} />
        <p><Button kind="danger" disabled={chosen.length === 0} busy={save.isPending} onClick={() => confirm(warn(chosen.length)) && save.mutate(chosen)}>{verb} {chosen.length > 0 && chosen.length}</Button></p>
      </>}
    </section>
  )
}
