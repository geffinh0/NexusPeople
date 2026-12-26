import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate, useParams } from 'react-router'
import { useAddress } from '../params'
import { api, ApiError, useApi, useCan, useSave, useStructure, type StructureKind } from '../api'
import { ago, formatDate, formatDateTime, plural, today } from '../format'
import { Button, CheckList, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, Status, toast } from '../ui'
import { DocumentsPanel } from './Documents'
import { PersonPicker } from './People'
import { FieldInputs, type CustomField } from './Tasks'

interface Vacancy {
  id: string; title: string; description: string; departmentId: string | null; department: string | null; unitId: string | null; unit: string | null; positionId: string | null; position: string | null; openings: number
  ownerId: string | null; owner: string | null; status: 'OPEN' | 'PAUSED' | 'FILLED' | 'CANCELLED'; openedOn: string; targetOn: string | null; closedOn: string | null; late: boolean; inProgress: number; hired: number
}
interface Candidate { id: string; vacancyId: string; name: string; email: string | null; phone: string | null; origin: string; stage: Stage; employeeId: string | null; createdAt: string; stageAt: string; documents: number }
interface Person { id: string; name: string }
interface Text { id: string; name: string; subject: string; body: string }
interface Summary { open: number; remaining: number; late: number; inProgress: number; hired: number; averageDays: number | null; origins: { name: string; candidates: number; hired: number }[] }

const STATUS = { OPEN: 'Aberta', PAUSED: 'Pausada', FILLED: 'Preenchida', CANCELLED: 'Cancelada' }
const STAGE = { NEW: 'Recebido', SCREENING: 'Triagem', INTERVIEW: 'Entrevista', OFFER: 'Proposta', HIRED: 'Contratado', REJECTED: 'Não selecionado', WITHDRAWN: 'Desistiu' }
type Stage = keyof typeof STAGE
const ACTIVE: Stage[] = ['NEW', 'SCREENING', 'INTERVIEW', 'OFFER']
const VERDICT = { YES: 'Seguiria', MAYBE: 'Em dúvida', NO: 'Não seguiria' }
const DELIVERY = { PENDING: 'enviando', SENT: 'enviada', FAILED: 'não foi enviada: o servidor de e-mail não respondeu', REFUSED: 'não foi entregue: confira o e-mail do candidato' }
const closed = (v: Vacancy) => v.status === 'FILLED' || v.status === 'CANCELLED'

export function Vacancies() {
  const navigate = useNavigate()
  const [params, setParams] = useAddress()
  const [adding, setAdding] = useState(false)
  const [texts, setTexts] = useState(false)
  const manages = useCan()('RECRUITING_MANAGE')
  const summary = useApi<Summary>('/vacancies/summary', manages)
  const showClosed = params.get('encerradas') === 'sim'
  return (
    <>
      <PageHead title="Vagas" lead={!manages && 'As seleções em que você participa.'}>{manages && <><Button onClick={() => setTexts(true)}>Textos para candidatos</Button><Button kind="primary" onClick={() => setAdding(true)}>Abrir vaga</Button></>}</PageHead>
      {manages && <Loaded query={summary}>
        {(s) => <>
          <section className="headline work" aria-label="Resumo do recrutamento">
            <div><b>{s.open}</b><span>{s.open === 1 ? 'vaga aberta' : 'vagas abertas'}</span></div>
            <div><b>{s.remaining}</b><span>{s.remaining === 1 ? 'posição a preencher' : 'posições a preencher'}</span></div>
            <div><b className={s.late ? 'late' : ''}>{s.late}</b><span>fora do prazo</span></div>
            <div><b>{s.inProgress}</b><span>{s.inProgress === 1 ? 'candidato em andamento' : 'candidatos em andamento'}</span></div>
            {s.averageDays !== null && <div><b>{Math.round(s.averageDays)}</b><span>dias, em média, até contratar</span></div>}
          </section>
          {s.origins.length > 0 && <details className="origins"><summary>De onde vieram os candidatos em 12 meses</summary>
            <div className="table-wrap narrow"><table><thead><tr><th>Origem</th><th>Candidatos</th><th>Contratados</th></tr></thead><tbody>{s.origins.map((o) => <tr key={o.name}><td>{o.name}</td><td>{o.candidates}</td><td>{o.hired}</td></tr>)}</tbody></table></div></details>}
        </>}
      </Loaded>}
      <div className="filters"><Select label="Mostrar" options={[['', 'Em andamento'], ['sim', 'Encerradas']]} value={showClosed ? 'sim' : ''} onChange={(e) => setParams(e.target.value ? { encerradas: 'sim' } : {}, { replace: true })} /></div>
      <Loaded query={useApi<Vacancy[]>('/vacancies?closed=' + showClosed)}>
        {(list) => list.length === 0 ? <Empty title={showClosed ? 'Nenhuma vaga encerrada' : 'Nenhuma vaga em andamento'}>{!manages && <p>As vagas aparecem aqui quando quem conduz a seleção inclui você.</p>}</Empty> : (
          <div className="table-wrap"><table>
            <thead><tr><th>Vaga</th><th>Onde</th><th>Preenchidas</th><th>Candidatos</th><th>{showClosed ? 'Encerrada' : 'Prazo'}</th><th>Quem conduz</th><th>Situação</th></tr></thead>
            <tbody>{list.map((v) => <tr key={v.id}><td><Link to={'/vagas/' + v.id}><b>{v.title}</b></Link></td><td>{[v.department, v.unit].filter(Boolean).join(', ') || '—'}</td><td>{v.hired} de {v.openings}</td><td>{v.inProgress}</td>
              <td>{showClosed ? v.closedOn && formatDate(v.closedOn) : v.targetOn ? <span className={v.late ? 'late' : ''}>{formatDate(v.targetOn)}{v.late && ' · atrasada'}</span> : 'Sem prazo'}</td><td>{v.owner ?? '—'}</td>
              <td><Status tone={v.status === 'OPEN' ? 'ok' : 'off'}>{STATUS[v.status]}</Status></td></tr>)}</tbody>
          </table></div>
        )}
      </Loaded>
      {texts && <Texts onClose={() => setTexts(false)} />}
      {adding && <VacancyForm onClose={() => setAdding(false)} onSaved={(id) => navigate('/vagas/' + id)} />}
    </>
  )
}

function VacancyForm({ vacancy: v, participants = [], onClose, onSaved }: { vacancy?: Vacancy; participants?: Person[]; onClose: () => void; onSaved?: (id: string) => void }) {
  const can = useCan()
  const structure = useStructure()
  const users = useApi<{ id: string; name: string }[]>('/tasks/people', can('TASKS_USE'))
  const eligible = useApi<Person[]>('/vacancies/people')
  const [team, setTeam] = useState(participants.map((p) => p.id))
  const people = [...eligible.data ?? [], ...participants.filter((p) => eligible.data && !eligible.data.some((e) => e.id === p.id))]
  const defaults = { title: v?.title ?? '', description: v?.description ?? '', departmentId: v?.departmentId ?? '', unitId: v?.unitId ?? '', positionId: v?.positionId ?? '', openings: String(v?.openings ?? 1), ownerId: v?.ownerId ?? '',
    openedOn: v?.openedOn ?? today(), targetOn: v?.targetOn ?? '', status: v?.status ?? 'OPEN' }
  const form = useForm({ defaultValues: defaults })
  const save = useSave((x: typeof defaults) => api<{ id: string } | undefined>(v ? 'PUT' : 'POST', '/vacancies' + (v ? '/' + v.id : ''), { ...Object.fromEntries(Object.entries(x).map(([k, y]) => [k, y || null])), openings: Number(x.openings), participants: team }),
    'Vaga salva.', (r) => { onClose(); if (r) onSaved?.(r.id) })
  const options = (kind: StructureKind, chosen?: string | null): [string, string][] => structure.data?.[kind].filter((i) => i.active || i.id === chosen).map((i) => [i.id, i.name]) ?? []
  const pick = (name: 'departmentId' | 'unitId' | 'positionId' | 'ownerId' | 'status') => ({ value: form.watch(name), ...form.register(name) })
  return (
    <Dialog title={v ? 'Editar vaga' : 'Abrir vaga'} onClose={onClose}>
      <form onSubmit={form.handleSubmit((x) => save.mutate(x))}>
        <Input label="Título" required maxLength={150} {...form.register('title')} />
        <Select label="Cargo" empty="Não definido" hint="Cargo, departamento e unidade vão para o cadastro de quem for contratado." options={options('POSITIONS', v?.positionId)} {...pick('positionId')} />
        <div className="grid"><Select label="Departamento" empty="Não definido" options={options('DEPARTMENTS', v?.departmentId)} {...pick('departmentId')} /><Select label="Unidade" empty="Não definida" options={options('UNITS', v?.unitId)} {...pick('unitId')} />
          <Input label="Posições" type="number" min={1} max={500} required {...form.register('openings')} /></div>
        <div className="grid"><Input label="Aberta em" type="date" required {...form.register('openedOn')} /><Input label="Prazo" type="date" {...form.register('targetOn')} />
          {users.data && <Select label="Quem conduz" empty="Ninguém ainda" options={users.data.map((u) => [u.id, u.name])} {...pick('ownerId')} />}</div>
        <Field label="Descrição">{(ids) => <textarea rows={4} maxLength={5000} {...form.register('description')} {...ids} />}</Field>
        {v && <Select label="Situação" options={Object.entries(STATUS)} {...pick('status')} />}
        {people.length > 0 && <details className="origins"><summary>Quem participa da escolha{team.length > 0 && ` (${team.length})`}</summary>
          <CheckList legend="Pessoas" hint="Veem os candidatos e os currículos desta vaga, sem os contatos, e dão o parecer. Cada uma recebe um aviso." options={people.map((p) => [p.id, p.name])} value={team} onChange={setTeam} /></details>}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

/** Mensagem por e-mail a um ou mais candidatos. */
function MessageDialog({ candidates, choose, onClose }: { candidates: Candidate[]; choose?: boolean; onClose: () => void }) {
  const texts = useApi<Text[]>('/candidate-templates')
  const reachable = candidates.filter((c) => c.email)
  const [to, setTo] = useState(choose ? [] : reachable.map((c) => c.id))
  const [v, setV] = useState({ subject: '', body: '' })
  const save = useSave(() => api<{ sent: number }>('POST', '/candidates/messages', { ...v, candidateIds: to }), undefined, (r) => { toast(r.sent === 1 ? 'Mensagem a caminho.' : `${r.sent} mensagens a caminho.`); onClose() })
  return (
    <Dialog title={choose ? 'Escrever para candidatos' : `Escrever para ${candidates[0]!.name}`} onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        {choose && <CheckList legend="Para" hint={reachable.length < candidates.length ? 'Cada um recebe a sua, sem ver os demais. Quem não tem e-mail não aparece aqui.' : 'Cada um recebe a sua, sem ver os demais.'} options={reachable.map((c) => [c.id, `${c.name} · ${STAGE[c.stage]}`])} value={to} onChange={setTo} />}
        {texts.data && texts.data.length > 0 && <Select label="Começar de um texto pronto" empty="Escrever do zero" options={texts.data.map((t) => [t.id, t.name])} onChange={(e) => { const t = texts.data!.find((x) => x.id === e.target.value); if (t) setV({ subject: t.subject, body: t.body }) }} />}
        <Input label="Assunto" required maxLength={200} value={v.subject} onChange={(e) => setV({ ...v, subject: e.target.value })} />
        <Field label="Mensagem" hint="{nome}, {vaga} e {empresa} são preenchidos no envio. A resposta chega no seu e-mail.">{(ids) => <textarea rows={9} required maxLength={5000} value={v.body} onChange={(e) => setV({ ...v, body: e.target.value })} {...ids} />}</Field>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" disabled={to.length === 0} busy={save.isPending}>{to.length > 1 ? `Enviar para ${to.length}` : 'Enviar'}</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

/** Textos prontos para as mensagens a candidatos. */
function Texts({ onClose }: { onClose: () => void }) {
  const [t, setT] = useState<Omit<Text, 'id'> & { id?: string }>()
  const save = useSave(() => api(t!.id ? 'PUT' : 'POST', '/candidate-templates' + (t!.id ? '/' + t!.id : ''), { name: t!.name, subject: t!.subject, body: t!.body }), 'Texto salvo.', () => setT(undefined))
  const remove = useSave(() => api('DELETE', '/candidate-templates/' + t!.id), 'Texto excluído.', () => setT(undefined))
  const list = useApi<Text[]>('/candidate-templates')
  return (
    <Dialog title="Textos para candidatos" onClose={onClose}>
      {!t ? <>
        <Loaded query={list}>{(texts) => texts.length === 0 ? <p className="muted">Nenhum texto ainda.</p> : <ul className="links">{texts.map((x) => <li key={x.id}>{x.name}<Button kind="quiet" aria-label={`Editar ${x.name}`} onClick={() => setT(x)}>Editar</Button></li>)}</ul>}</Loaded>
        <div className="form-actions"><Button onClick={() => setT({ name: '', subject: '', body: '' })}>Novo texto</Button></div>
      </> : (
        <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
          <Input label="Nome" required maxLength={80} value={t.name} onChange={(e) => setT({ ...t, name: e.target.value })} />
          <Input label="Assunto" required maxLength={200} value={t.subject} onChange={(e) => setT({ ...t, subject: e.target.value })} />
          <Field label="Mensagem" hint="{nome}, {vaga} e {empresa} são preenchidos no envio.">{(ids) => <textarea rows={9} required maxLength={5000} value={t.body} onChange={(e) => setT({ ...t, body: e.target.value })} {...ids} />}</Field>
          <ErrorNote error={save.error ?? remove.error} />
          <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={() => setT(undefined)}>Voltar</Button>{t.id && <Button kind="danger" busy={remove.isPending} onClick={() => confirm(`Excluir o texto ${t.name}?`) && remove.mutate(undefined)}>Excluir</Button>}</div>
        </form>
      )}
    </Dialog>
  )
}

const useMail = (on: boolean) => useApi<{ available: boolean }>('/notifications/email', on).data?.available ?? false

export function VacancyPage() {
  const { id } = useParams()
  const [dialog, setDialog] = useState<'edit' | 'add' | 'write'>()
  const mail = useMail(useCan()('RECRUITING_MANAGE'))
  return (
    <Loaded query={useApi<{ vacancy: Vacancy; candidates: Candidate[]; participants: Person[]; manages: boolean }>('/vacancies/' + id)}>
      {({ vacancy: v, candidates, participants, manages }) => {
        const groups = [...ACTIVE, 'HIRED', 'REJECTED', 'WITHDRAWN'].map((s) => [s as Stage, candidates.filter((c) => c.stage === s)] as const).filter(([, list]) => list.length > 0)
        return <>
          <Link className="back" to="/vagas">← Vagas</Link>
          <PageHead title={v.title} lead={<><Status tone={v.status === 'OPEN' ? 'ok' : 'off'}>{STATUS[v.status]}</Status> {v.hired} de {plural(v.openings, 'posição preenchida', 'posições preenchidas')}</>}>
            {manages && <Button onClick={() => setDialog('edit')}>Editar vaga</Button>}{manages && mail && candidates.some((c) => c.email) && <Button onClick={() => setDialog('write')}>Escrever para candidatos</Button>}{manages && !closed(v) && <Button kind="primary" onClick={() => setDialog('add')}>Adicionar candidato</Button>}
          </PageHead>
          <dl className="sheet wide">
            {([['Cargo', v.position], ['Departamento', v.department], ['Unidade', v.unit], ['Quem conduz', v.owner], ['Quem participa', participants.map((p) => p.name).join(', ')], ['Aberta em', formatDate(v.openedOn)], ['Prazo', v.targetOn && formatDate(v.targetOn)], ['Encerrada em', v.closedOn && formatDate(v.closedOn)]] as const)
              .filter(([, x]) => x).map(([k, x]) => <div key={k}><dt>{k}</dt><dd>{x}</dd></div>)}
          </dl>
          {v.description && <p className="prose">{v.description}</p>}
          {candidates.length === 0 && <Empty title="Nenhum candidato ainda" />}
          {groups.map(([stage, list]) => (
            <section key={stage} className="stage"><h2>{STAGE[stage]} <span className="muted">{list.length}</span></h2>
              <ul className="attention">{list.map((c) => <li key={c.id}><Link to={'/candidatos/' + c.id}>{c.name}<span>{[c.origin, `nesta etapa ${ago(c.stageAt)}`, c.documents > 0 && plural(c.documents, 'documento', 'documentos')].filter(Boolean).join(' · ')}</span></Link></li>)}</ul></section>
          ))}
          {dialog === 'edit' && <VacancyForm vacancy={v} participants={participants} onClose={() => setDialog(undefined)} />}
          {dialog === 'write' && <MessageDialog candidates={candidates} choose onClose={() => setDialog(undefined)} />}
          {dialog === 'add' && <CandidateForm vacancyId={v.id} onClose={() => setDialog(undefined)} />}
        </>
      }}
    </Loaded>
  )
}

function CandidateForm({ vacancyId, candidate: c, onClose }: { vacancyId: string; candidate?: Candidate; onClose: () => void }) {
  const navigate = useNavigate()
  const form = useForm({ defaultValues: { name: c?.name ?? '', email: c?.email ?? '', phone: c?.phone ?? '', origin: c?.origin ?? '' } })
  const save = useSave((v: { name: string; email: string; phone: string; origin: string }) => api<{ id: string } | undefined>(c ? 'PUT' : 'POST', c ? '/candidates/' + c.id : `/vacancies/${vacancyId}/candidates`, { ...v, email: v.email || null }), 'Candidato salvo.',
    (r) => { onClose(); if (r) navigate('/candidatos/' + r.id) })
  return (
    <Dialog title={c ? 'Editar candidato' : 'Adicionar candidato'} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Input label="Nome" required maxLength={200} autoComplete="off" {...form.register('name')} />
        <Input label="E-mail" type="email" maxLength={200} autoComplete="off" {...form.register('email')} />
        <Input label="Telefone" type="tel" maxLength={50} autoComplete="off" {...form.register('phone')} />
        <Input label="Como chegou" maxLength={100} list="origens" placeholder="Indicação, site, agência…" autoComplete="off" {...form.register('origin')} />
        <datalist id="origens">{['Indicação', 'Site da empresa', 'LinkedIn', 'Agência', 'Banco de currículos'].map((o) => <option key={o} value={o} />)}</datalist>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

export function CandidatePage() {
  const { id } = useParams()
  const can = useCan()
  const navigate = useNavigate()
  const [dialog, setDialog] = useState<'edit' | 'hire' | 'write'>()
  const mail = useMail(can('RECRUITING_MANAGE'))
  const [verdict, setVerdict] = useState('')
  const [opinion, setOpinion] = useState('')
  const give = useSave(() => api('POST', `/candidates/${id}/opinions`, { verdict, body: opinion }), 'Parecer registrado.', () => { setVerdict(''); setOpinion('') })
  const [comment, setComment] = useState('')
  const [stage, setStage] = useState<Stage>()
  const [note, setNote] = useState('')
  const move = useSave(() => api('POST', `/candidates/${id}/stage`, { stage, note }), 'Etapa atualizada.', () => { setStage(undefined); setNote('') })
  const undo = useSave(() => api<{ pendingProcesses: number }>('POST', `/candidates/${id}/undo-hire`), undefined, (r) => toast(r.pendingProcesses > 0 ? 'Contratação desfeita. Peça a quem gerencia as tarefas para cancelar o processo de admissão.' : 'Contratação desfeita. A posição voltou a ficar aberta.'))
  const send = useSave(() => api('POST', `/candidates/${id}/comments`, { body: comment }), undefined, () => setComment(''))
  const remove = useSave((_: string) => api('DELETE', '/candidates/' + id), 'Candidato excluído.', () => navigate('/vagas'))
  return (
    <Loaded query={useApi<{ candidate: Candidate; vacancy: Vacancy; manages: boolean; events: { id: number; kind: string; body: string; verdict: keyof typeof VERDICT | null; subject: string | null; delivery: keyof typeof DELIVERY | null; actor: string; createdAt: string }[] }>('/candidates/' + id)}>
      {({ candidate: c, vacancy: v, events, manages }) => <>
        <Link className="back" to={'/vagas/' + v.id}>← {v.title}</Link>
        <PageHead title={c.name} lead={<Status tone={ACTIVE.includes(c.stage) || c.stage === 'HIRED' ? 'ok' : 'off'}>{STAGE[c.stage]}</Status>}>
          {manages && <Button onClick={() => setDialog('edit')}>Editar</Button>}
          {manages && mail && c.email && <Button onClick={() => setDialog('write')}>Escrever</Button>}
          {manages && c.stage !== 'HIRED' && !closed(v) && can('PEOPLE_EDIT') && <Button kind="primary" onClick={() => setDialog('hire')}>Contratar</Button>}
        </PageHead>
        <ErrorNote error={move.error ?? remove.error ?? undo.error} />
        {c.employeeId && <p className="note">Contratado. {can('PEOPLE_VIEW') && <Link to={'/pessoas/' + c.employeeId}>Abrir o cadastro em Pessoas</Link>} {can('PEOPLE_EDIT') && <Button kind="quiet" busy={undo.isPending} onClick={() => confirm(`${c.name} não vai entrar na empresa? O cadastro fica como não admitido, a posição volta a ficar aberta e o processo de admissão é cancelado.`) && undo.mutate(undefined)}>Desfazer a contratação</Button>}</p>}
        <div className="split">
          <section className="panel">
            {manages && c.stage !== 'HIRED' && <Select label="Etapa" options={Object.entries(STAGE).filter(([k]) => k !== 'HIRED')} value={stage ?? c.stage} onChange={(e) => setStage(e.target.value as Stage)} />}
            {stage && stage !== c.stage && <form className="setting" onSubmit={(e) => { e.preventDefault(); move.mutate(undefined) }}>
              <Field label={stage === 'REJECTED' || stage === 'WITHDRAWN' ? 'Motivo' : 'Comentário'} hint="Opcional. Fica na conversa, e o candidato pode pedir para ver.">{(ids) => <textarea rows={2} maxLength={2000} value={note} onChange={(e) => setNote(e.target.value)} {...ids} />}</Field>
              <div className="actions"><Button type="submit" kind="primary" busy={move.isPending}>Passar para {STAGE[stage].toLowerCase()}</Button><Button kind="quiet" onClick={() => setStage(undefined)}>Desfazer</Button></div></form>}
            <dl className="sheet">{([['E-mail', c.email && <a href={'mailto:' + c.email}>{c.email}</a>], ['Telefone', c.phone && <a href={'tel:' + c.phone.replace(/[^+\d]/g, '')}>{c.phone}</a>], ['Como chegou', c.origin], ['Recebido em', formatDateTime(c.createdAt)]] as const).filter(([, x]) => x).map(([k, x]) => <div key={k}><dt>{k}</dt><dd>{x}</dd></div>)}</dl>
            <h2>Conversa</h2>
            <ol className="history">{events.map((e, i) => <li key={i}><p className="prose">{e.kind === 'CREATED' ? 'Candidato adicionado' : e.kind === 'STAGE' ? <>Passou para <b>{e.body}</b></> : e.kind === 'OPINION' ? <><Status tone={e.verdict === 'YES' ? 'ok' : e.verdict === 'NO' ? 'off' : 'warn'}>{VERDICT[e.verdict!]}</Status> {e.body}</> : e.kind === 'MESSAGE' ? <><b>{e.subject}</b>{'\n'}{e.body}</> : e.body}</p><small>{e.kind === 'MESSAGE' && <><span className={e.delivery === 'FAILED' || e.delivery === 'REFUSED' ? 'late' : ''}>Mensagem {DELIVERY[e.delivery!]}</span> · </>}{e.actor} · <time title={formatDateTime(e.createdAt)}>{ago(e.createdAt)}</time></small></li>)}</ol>
            {c.stage !== 'HIRED' && <details className="origins" open={!manages}><summary>Dar o seu parecer</summary><form onSubmit={(e) => { e.preventDefault(); give.mutate(undefined) }}>
              <Select label="Você seguiria com esta pessoa?" empty="Escolha" required options={Object.entries(VERDICT)} value={verdict} onChange={(e) => setVerdict(e.target.value)} />
              <Field label="Por quê" hint="Escreva só o que diz respeito à vaga: o candidato pode pedir para ver.">{(ids) => <textarea rows={3} required maxLength={5000} value={opinion} onChange={(e) => setOpinion(e.target.value)} {...ids} />}</Field>
              <ErrorNote error={give.error} />
              <div className="form-actions"><Button type="submit" kind={manages ? 'plain' : 'primary'} busy={give.isPending}>Registrar parecer</Button></div>
            </form></details>}
            {manages && <form onSubmit={(e) => { e.preventDefault(); send.mutate(undefined) }}>
              <Field label="Comentário" hint="Escreva só o que diz respeito à vaga: o candidato pode pedir para ver.">{(ids) => <textarea rows={3} required maxLength={5000} value={comment} onChange={(e) => setComment(e.target.value)} {...ids} />}</Field>
              <ErrorNote error={send.error} />
              <div className="form-actions"><Button type="submit" busy={send.isPending}>Comentar</Button></div>
            </form>}
          </section>
          <div>
            <DocumentsPanel owner={{ candidateId: c.id }} canAdd={manages} categoryName="Currículo" />
            {can('RECRUITING_DELETE') && <section className="panel"><h2>Excluir</h2><p className="muted">Apaga os dados, a conversa e os arquivos deste candidato.{c.employeeId && ' O cadastro em Pessoas não muda.'}</p>
              <p><Button kind="danger" busy={remove.isPending} onClick={() => confirm(`Excluir ${c.name} e os arquivos? Não dá para desfazer.`) && remove.mutate('')}>Excluir candidato</Button></p></section>}
          </div>
        </div>
        {dialog === 'edit' && <CandidateForm vacancyId={v.id} candidate={c} onClose={() => setDialog(undefined)} />}
        {dialog === 'write' && <MessageDialog candidates={[c]} onClose={() => setDialog(undefined)} />}
        {dialog === 'hire' && <HireDialog candidate={c} vacancy={v} onClose={() => setDialog(undefined)} />}
      </>}
    </Loaded>
  )
}

function HireDialog({ candidate, vacancy, onClose }: { candidate: Candidate; vacancy: Vacancy; onClose: () => void }) {
  const can = useCan()
  const navigate = useNavigate()
  const templates = useApi<{ id: string; name: string; active: boolean; fields: CustomField[] }[]>('/process-templates', can('TASKS_MANAGE'))
  const [v, setV] = useState({ hiredOn: '', templateId: '', fields: {} as Record<string, string> })
  const [returning, setReturning] = useState(false)
  const [person, setPerson] = useState<{ id: string; name: string }>()
  const template = templates.data?.find((t) => t.id === v.templateId)
  const save = useSave((sameName: boolean) => api<{ employeeId: string }>('POST', `/candidates/${candidate.id}/hire`, { ...v, templateId: v.templateId || null, sameName, employeeId: returning ? person!.id : null }), 'Contratação registrada.',
    (r) => { onClose(); if (can('PEOPLE_VIEW')) navigate('/pessoas/' + r.employeeId) })
  const twin = !returning && save.error instanceof ApiError && save.error.status === 409 && save.error.message.includes('confirme')
  return (
    <Dialog title={`Contratar ${candidate.name}`} onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(twin) }}>
        <p>{returning ? 'Atualiza o cadastro que já existe' : 'Cria o cadastro em Pessoas'}{[vacancy.position, vacancy.department, vacancy.unit].some(Boolean) && `, com ${[vacancy.position, vacancy.department, vacancy.unit].filter(Boolean).join(', ')}`}. Os documentos vão junto.</p>
        {can('PEOPLE_VIEW') && <label className="toggle"><input type="checkbox" checked={returning} onChange={(e) => setReturning(e.target.checked)} />Já trabalhou aqui e está voltando</label>}
        {returning && <PersonPicker label="Cadastro anterior" hint="O vínculo anterior continua no histórico." value={person} onChange={setPerson} />}
        <Input label="Admissão" type="date" required value={v.hiredOn} onChange={(e) => setV({ ...v, hiredOn: e.target.value })} />
        {templates.data && <Select label="Iniciar processo" empty="Nenhum" options={templates.data.filter((t) => t.active).map((t) => [t.id, t.name])} value={v.templateId} onChange={(e) => setV({ ...v, templateId: e.target.value })} />}
        {template && <FieldInputs fields={template.fields} values={v.fields} onChange={(fields) => setV({ ...v, fields })} />}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" disabled={returning && !person} busy={save.isPending}>{twin ? 'É outra pessoa, contratar' : 'Contratar'}</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}
