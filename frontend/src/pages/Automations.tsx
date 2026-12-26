import { useState, type ReactNode } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { api, useApi, useCan, useSave, useStructure } from '../api'
import { ago, formatDateTime, plural, STATUS } from '../format'
import { Button, CheckList, Empty, ErrorNote, Input, Loaded, PageHead, Select, Status } from '../ui'

interface Config { field: string | null; days: number; onlyProblems: boolean; templateId: string | null; result: string | null; department: string | null; unit: string | null; position: string | null; status: string | null }
interface Action { type: 'CREATE_TASK' | 'START_PROCESS' | 'NOTIFY'; text: string | null; description: string | null; days: number; assigneeId: string | null; priority: string | null; templateId: string | null; users: string[] }
interface Rule { name: string; active: boolean; trigger: string; config: Config; actions: Action[] }
interface Automation extends Rule { id: string; responsible: string | null; lastRunAt: string | null; lastStatus: string | null; runs: number }
interface Run { id: string; status: 'PENDING' | 'DONE' | 'FAILED' | 'SKIPPED'; message: string | null; createdAt: string; subjectId: string | null }

const TRIGGER: Record<string, string> = {
  EMPLOYEE_CREATED: 'Um colaborador é cadastrado', EMPLOYEE_CHANGED: 'Um dado do colaborador muda', EMPLOYEE_DATE: 'Chega uma data do colaborador',
  TASK_OVERDUE: 'Uma tarefa atrasa', PROCESS_FINISHED: 'Um processo termina', IMPORT_DONE: 'Uma importação é concluída', CONNECTOR_FAILED: 'A busca em uma API falha',
}
const FIELD: Record<string, string> = { STATUS: 'Situação', DEPARTMENT: 'Departamento', UNIT: 'Unidade', POSITION: 'Cargo' }
const DATE: Record<string, string> = { HIRED_ON: 'admissão', TERMINATED_ON: 'desligamento' }
const ACTION = { CREATE_TASK: 'Criar tarefa', START_PROCESS: 'Iniciar processo', NOTIFY: 'Avisar pessoas' }
const RUN = { PENDING: 'Na fila', DONE: 'Executada', FAILED: 'Falhou', SKIPPED: 'Não rodou' }
const CONFIG: Config = { field: null, days: 0, onlyProblems: false, templateId: null, result: null, department: null, unit: null, position: null, status: null }
const newAction = (type: Action['type'], me: string | null): Action => ({ type, text: '', description: '', days: 0, assigneeId: me, priority: 'NORMAL', templateId: null, users: [] })

function when({ trigger, config: c }: Rule) {
  if (trigger === 'EMPLOYEE_CHANGED') return `${FIELD[c.field ?? ''] ?? 'Um dado'} do colaborador muda`
  if (trigger === 'EMPLOYEE_DATE') return c.days === 0 ? `No dia da ${DATE[c.field ?? '']}`.replace('da desl', 'do desl') : `${plural(Math.abs(c.days), 'dia', 'dias')} ${c.days < 0 ? 'antes' : 'depois'} ${c.field === 'HIRED_ON' ? 'da' : 'do'} ${DATE[c.field ?? '']}`
  return TRIGGER[trigger]!
}

/** Pontos de partida para o que quase toda empresa faz à mão. */
const IDEAS: [string, Omit<Rule, 'active'>][] = [
  ['Avaliar o fim da experiência, 40 dias após a admissão', { name: 'Fim da experiência', trigger: 'EMPLOYEE_DATE', config: { ...CONFIG, field: 'HIRED_ON', days: 40 }, actions: [{ ...newAction('CREATE_TASK', null), text: 'Avaliar o contrato de experiência', days: 3, priority: 'HIGH' }] }],
  ['Preparar a chegada de quem é cadastrado', { name: 'Chegada de colaborador', trigger: 'EMPLOYEE_CREATED', config: { ...CONFIG, status: 'ACTIVE' }, actions: [{ ...newAction('CREATE_TASK', null), text: 'Preparar equipamento e acessos', days: 2 }] }],
  ['Conferir importações com linhas de fora', { name: 'Importação com pendências', trigger: 'IMPORT_DONE', config: { ...CONFIG, onlyProblems: true }, actions: [{ ...newAction('CREATE_TASK', null), text: 'Corrigir as linhas que não entraram', days: 1 }] }],
]

export function Automations() {
  const navigate = useNavigate()
  return (
    <>
      <PageHead title="Automações" lead="Quando algo acontece, a plataforma cria a tarefa, inicia o processo ou avisa quem precisa saber."><Button kind="primary" onClick={() => navigate('/automacoes/nova')}>Nova automação</Button></PageHead>
      <Loaded query={useApi<Automation[]>('/automations')}>
        {(list) => list.length === 0 ? (
          <Empty title="Nenhuma automação ainda"><p>Comece por uma destas ou crie a sua.</p>
            <ul className="ideas">{IDEAS.map(([text], i) => <li key={text}><Link to={'/automacoes/nova?ideia=' + i}>{text}</Link></li>)}</ul></Empty>
        ) : (
          <div className="table-wrap"><table>
            <thead><tr><th>Automação</th><th>Quando</th><th>Então</th><th>Última execução</th><th>Situação</th></tr></thead>
            <tbody>{list.map((a) => (
              <tr key={a.id}><td><Link to={'/automacoes/' + a.id}><b>{a.name}</b></Link></td><td>{when(a)}</td><td>{a.actions.map((x) => ACTION[x.type]).join(', ')}</td>
                <td>{a.lastRunAt ? ago(a.lastRunAt) : 'Nenhuma'}</td><td><Status tone={!a.active ? 'off' : a.lastStatus === 'FAILED' ? 'warn' : 'ok'}>{!a.active ? 'Pausada' : a.lastStatus === 'FAILED' ? 'Falhou' : 'Ativa'}</Status></td></tr>
            ))}</tbody>
          </table></div>
        )}
      </Loaded>
    </>
  )
}

export function AutomationPage() {
  const { id } = useParams()
  const list = useApi<Automation[]>('/automations')
  const users = useApi<{ id: string; name: string }[]>('/tasks/people')
  const session = useApi<{ user: { name: string } }>('/session')
  const idea = new URLSearchParams(location.search).get('ideia')
  return (
    <>
      <Link className="back" to="/automacoes">← Automações</Link>
      <Loaded query={list}>{(all) => <Loaded query={users}>{(people) => {
        const found = all.find((a) => a.id === id)
        if (!found && id !== 'nova') return <Empty title="Esta automação não existe mais" />
        const me = people.find((u) => u.name === session.data?.user.name)?.id ?? null
        const base = idea ? IDEAS[Number(idea)]?.[1] : undefined
        const start: Rule = found ?? (base ? { ...base, active: true, actions: base.actions.map((a) => ({ ...a, assigneeId: me })) } : { name: '', active: true, trigger: 'EMPLOYEE_CREATED', config: CONFIG, actions: [newAction('CREATE_TASK', me)] })
        return <Editor key={found?.id ?? 'nova'} id={found?.id} start={start} people={people} me={me} responsible={found?.responsible} />
      }}</Loaded>}</Loaded>
    </>
  )
}

function Editor({ id, start, people, me, responsible }: { id?: string; start: Rule; people: { id: string; name: string }[]; me: string | null; responsible?: string | null }) {
  const navigate = useNavigate()
  const structure = useStructure()
  const templates = useApi<{ id: string; name: string; active: boolean }[]>('/process-templates')
  const [r, setR] = useState<Rule>({ name: start.name, active: start.active, trigger: start.trigger, config: { ...CONFIG, ...start.config }, actions: start.actions })
  const c = r.config
  const config = (part: Partial<Config>) => setR({ ...r, config: { ...c, ...part } })
  const action = (i: number, part: Partial<Action>) => setR({ ...r, actions: r.actions.map((a, j) => (i === j ? { ...a, ...part } : a)) })
  const save = useSave(async () => (id ? (await api('PUT', '/automations/' + id, r), id) : (await api<{ id: string }>('POST', '/automations', r)).id), 'Automação salva.', (saved) => navigate('/automacoes/' + saved, { replace: true }))
  const remove = useSave(() => api('DELETE', '/automations/' + id), 'Automação excluída.', () => navigate('/automacoes'))
  const about = r.trigger.startsWith('EMPLOYEE_')
  const pick = (kind: 'DEPARTMENTS' | 'UNITS' | 'POSITIONS'): [string, string][] => structure.data?.[kind].map((i) => [i.id, i.name]) ?? []
  const models: [string, string][] = templates.data?.filter((t) => t.active).map((t) => [t.id, t.name]) ?? []
  const members: [string, string][] = people.map((u) => [u.id, u.name])
  return (
    <>
      <PageHead title={id ? r.name || 'Automação' : 'Nova automação'} lead={id && responsible ? `Age com o acesso de ${responsible}.` : undefined} />
      <form className="rule" onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <Input label="Nome" required maxLength={120} value={r.name} onChange={(e) => setR({ ...r, name: e.target.value })} />
        <Part title="Quando">
          <Select label="Acontecimento" options={Object.entries(TRIGGER)} value={r.trigger} onChange={(e) => setR({ ...r, trigger: e.target.value, config: { ...CONFIG, field: { EMPLOYEE_CHANGED: 'STATUS', EMPLOYEE_DATE: 'HIRED_ON' }[e.target.value] ?? null } })} />
          {r.trigger === 'EMPLOYEE_CHANGED' && <Select label="Qual dado" options={Object.entries(FIELD)} value={c.field ?? ''} onChange={(e) => config({ field: e.target.value })} />}
          {r.trigger === 'EMPLOYEE_DATE' && <div className="grid"><Input label="Dias" type="number" min={0} max={365} required value={Math.abs(c.days)} onChange={(e) => config({ days: (c.days < 0 ? -1 : 1) * Number(e.target.value) })} />
            <Select label="Antes ou depois" options={[['1', 'Depois'], ['-1', 'Antes']]} value={c.days < 0 ? '-1' : '1'} onChange={(e) => config({ days: Math.abs(c.days || 1) * Number(e.target.value) })} />
            <Select label="De qual data" options={[['HIRED_ON', 'Admissão'], ['TERMINATED_ON', 'Desligamento']]} value={c.field ?? ''} onChange={(e) => config({ field: e.target.value })} /></div>}
        </Part>
        {(about || r.trigger === 'IMPORT_DONE' || r.trigger === 'PROCESS_FINISHED') && <Part title="Se">
          {about && <div className="grid"><Select label="Situação" empty="Qualquer uma" options={Object.entries(STATUS)} value={c.status ?? ''} onChange={(e) => config({ status: e.target.value || null })} />
            <Select label="Departamento" empty="Qualquer um" options={pick('DEPARTMENTS')} value={c.department ?? ''} onChange={(e) => config({ department: e.target.value || null })} />
            <Select label="Unidade" empty="Qualquer uma" options={pick('UNITS')} value={c.unit ?? ''} onChange={(e) => config({ unit: e.target.value || null })} />
            <Select label="Cargo" empty="Qualquer um" options={pick('POSITIONS')} value={c.position ?? ''} onChange={(e) => config({ position: e.target.value || null })} /></div>}
          {r.trigger === 'IMPORT_DONE' && <label className="toggle"><input type="checkbox" checked={c.onlyProblems} onChange={(e) => config({ onlyProblems: e.target.checked })} />Só quando linhas ficarem de fora</label>}
          {r.trigger === 'PROCESS_FINISHED' && <div className="grid"><Select label="Modelo" empty="Qualquer um" options={models} value={c.templateId ?? ''} onChange={(e) => config({ templateId: e.target.value || null })} />
            <Select label="Resultado" empty="Concluído ou recusado" options={[['DONE', 'Concluído'], ['REJECTED', 'Recusado']]} value={c.result ?? ''} onChange={(e) => config({ result: e.target.value || null })} /></div>}
        </Part>}
        <Part title="Então">
          {r.actions.map((a, i) => (
            <fieldset key={i} className="panel">
              <legend className="sr">Ação {i + 1}</legend>
              <Select label="Ação" options={Object.entries(ACTION)} value={a.type} onChange={(e) => action(i, newAction(e.target.value as Action['type'], me))} />
              {a.type === 'START_PROCESS' ? <Select label="Modelo de processo" required empty="Escolha…" options={models} value={a.templateId ?? ''} onChange={(e) => action(i, { templateId: e.target.value || null })} />
                : <Input label={a.type === 'NOTIFY' ? 'Aviso' : 'Título da tarefa'} required maxLength={200} value={a.text ?? ''} onChange={(e) => action(i, { text: e.target.value })} />}
              {a.type === 'NOTIFY' ? <CheckList legend="Quem recebe" options={members} value={a.users} onChange={(v) => action(i, { users: v })} /> : (
                <div className="grid"><Select label={a.type === 'START_PROCESS' ? 'Responsável padrão' : 'Responsável'} empty="Ninguém ainda" options={members} value={a.assigneeId ?? ''} onChange={(e) => action(i, { assigneeId: e.target.value || null })} />
                  {a.type === 'CREATE_TASK' && <><Input label="Prazo, em dias" type="number" min={0} max={365} required value={a.days} onChange={(e) => action(i, { days: Number(e.target.value) })} />
                    <Select label="Prioridade" options={[['LOW', 'Baixa'], ['NORMAL', 'Normal'], ['HIGH', 'Alta'], ['URGENT', 'Urgente']]} value={a.priority ?? 'NORMAL'} onChange={(e) => action(i, { priority: e.target.value })} /></>}</div>
              )}
              {r.actions.length > 1 && <Button kind="quiet" onClick={() => setR({ ...r, actions: r.actions.filter((_, j) => j !== i) })}>Remover ação</Button>}
            </fieldset>
          ))}
          {r.actions.length < 5 && <Button onClick={() => setR({ ...r, actions: [...r.actions, newAction('NOTIFY', me)] })}>Adicionar ação</Button>}
        </Part>
        <label className="toggle"><input type="checkbox" checked={r.active} onChange={(e) => setR({ ...r, active: e.target.checked })} />Automação ativa</label>
        <p className="muted">Vale para o que acontecer daqui em diante e age com o seu acesso. Se mais de 50 casos chegarem de uma vez, não roda e avisa você.</p>
        <ErrorNote error={save.error ?? remove.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar automação</Button>
          {id && <Button kind="danger" busy={remove.isPending} onClick={() => confirm('Excluir a automação e o histórico dela?') && remove.mutate(undefined)}>Excluir</Button>}</div>
      </form>
      {id && <Runs id={id} trigger={r.trigger} />}
    </>
  )
}

const Part = ({ title, children }: { title: string; children: ReactNode }) => <section className="part"><h2>{title}</h2><div>{children}</div></section>

function Runs({ id, trigger }: { id: string; trigger: string }) {
  const can = useCan()
  const path = trigger.startsWith('EMPLOYEE_') ? '/pessoas/' : { TASK_OVERDUE: '/tarefas/', PROCESS_FINISHED: '/processos/', IMPORT_DONE: '/integracoes/importacoes/', CONNECTOR_FAILED: '/integracoes/conexao/' }[trigger]
  return (
    <section className="runs">
      <h2>Execuções</h2>
      <Loaded query={useApi<Run[]>(`/automations/${id}/runs`)}>
        {(list) => list.length === 0 ? <Empty title="Ainda não rodou" /> : (
          <div className="table-wrap"><table>
            <thead><tr><th>Quando</th><th>Situação</th><th>Resultado</th><th>Origem</th></tr></thead>
            <tbody>{list.map((x) => <tr key={x.id}><td title={formatDateTime(x.createdAt)}>{ago(x.createdAt)}</td><td><Status tone={x.status === 'DONE' ? 'ok' : x.status === 'PENDING' ? 'off' : 'warn'}>{RUN[x.status]}</Status></td><td>{x.message ?? '—'}</td><td>{x.subjectId && can('PEOPLE_VIEW') ? <Link to={path + x.subjectId}>Abrir</Link> : '—'}</td></tr>)}</tbody>
          </table></div>
        )}
      </Loaded>
    </section>
  )
}
