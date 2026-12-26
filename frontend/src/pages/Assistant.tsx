import { useEffect, useRef, useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { api, useApi, useSave, useSession } from '../api'
import { formatDate } from '../format'
import { Button, Empty, ErrorNote, Loaded, PageHead } from '../ui'

interface Proposal { title: string; description: string | null; dueOn: string | null; priority: string | null }
interface Answer { conversationId: string; text: string; consulted: string[]; links: { text: string; href: string }[]; proposals: Proposal[] }
interface Turn { question: string; answer?: Answer }

export const useAssistant = (enabled = true) => useApi<{ available: boolean; enabled: boolean }>('/assistant', enabled)

const IDEAS = ['Quantos colaboradores temos hoje, por departamento?', 'Como evoluiu o turnover nos últimos 6 meses?', 'Quais processos e tarefas estão atrasados?', 'Alguma integração está com problema?']

export function Assistant() {
  return <Loaded query={useAssistant()}>{(s) => (s.available && s.enabled ? <Chat /> : <Empty title="O assistente está desligado"><p>Quem administra a empresa pode ligá-lo em Administração, Empresa.</p></Empty>)}</Loaded>
}

function Chat() {
  const [turns, setTurns] = useState<Turn[]>([])
  const [text, setText] = useState('')
  const end = useRef<HTMLDivElement>(null)
  const last = turns.findLast((t) => t.answer)?.answer
  const ask = useSave((question: string) => api<Answer>('POST', '/assistant', { text: question, conversationId: last?.conversationId ?? null }), undefined, (answer) => {
    setTurns((all) => all.map((t, i) => (i === all.length - 1 ? { ...t, answer } : t)))
  })
  useEffect(() => { if (turns.length > 0) end.current?.scrollIntoView({ block: 'end' }) }, [turns, ask.isPending])
  const send = (question: string) => {
    if (!question.trim() || ask.isPending) return
    // Uma pergunta que falhou sai da tela quando a próxima é feita: ela não entrou na conversa.
    setTurns((all) => [...all.filter((t) => t.answer), { question }])
    setText('')
    ask.mutate(question)
  }
  return (
    <div className="chat">
      <PageHead title="Assistente" lead="Consulta os mesmos dados que você já pode ver. Pode errar: confira pelos atalhos antes de decidir.">
        {turns.length > 0 && <Button disabled={ask.isPending} onClick={() => { setTurns([]); ask.reset() }}>Nova conversa</Button>}
      </PageHead>
      {turns.length === 0 && <ul className="ideas">{IDEAS.map((q) => <li key={q}><Button onClick={() => send(q)}>{q}</Button></li>)}</ul>}
      <div className="turns" aria-live="polite">
        {turns.map((t, i) => (
          <article key={i}>
            <p className="question">{t.question}</p>
            {t.answer && <Reply answer={t.answer} />}
          </article>
        ))}
        {ask.isPending && <p className="muted">Consultando os dados…</p>}
        {ask.isError && <><ErrorNote error={ask.error} /><Button onClick={() => send(turns.at(-1)!.question)}>Tentar de novo</Button></>}
        <div ref={end} />
      </div>
      <form className="ask" onSubmit={(e) => { e.preventDefault(); send(text) }}>
        <textarea aria-label="Sua pergunta" placeholder="Pergunte sobre quadro, turnover, tarefas, processos ou integrações" rows={2} maxLength={2000} value={text} onChange={(e) => setText(e.target.value)}
          onKeyDown={(e) => { if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); send(text) } }} />
        <Button type="submit" kind="primary" busy={ask.isPending} disabled={!text.trim()}>Perguntar</Button>
      </form>
    </div>
  )
}

function Reply({ answer }: { answer: Answer }) {
  return (
    <div className="reply">
      <Plain text={answer.text} />
      {answer.proposals.map((p, i) => <ProposalCard key={i} proposal={p} />)}
      {answer.links.length > 0 && <p className="shortcuts">{answer.links.map((l) => <Link key={l.href} to={l.href}>{l.text}</Link>)}</p>}
      <small>{answer.consulted.length > 0 ? 'Consultou: ' + answer.consulted.join(', ') : 'Sem consulta aos dados da empresa'}</small>
    </div>
  )
}

function ProposalCard({ proposal: p }: { proposal: Proposal }) {
  const me = useSession().data?.user?.id ?? null
  const [created, setCreated] = useState<string | null>(null)
  const create = useSave(() => api<{ id: string }>('POST', '/tasks', { title: p.title, description: p.description ?? '', dueOn: p.dueOn, priority: p.priority ?? 'NORMAL', assigneeId: me }), 'Tarefa criada.', (r) => setCreated(r.id))
  return (
    <div className="panel proposal">
      <b>{p.title}</b>
      {p.description && <p>{p.description}</p>}
      <small>{p.dueOn ? 'Prazo ' + formatDate(p.dueOn) : 'Sem prazo'} · para você</small>
      <ErrorNote error={create.error} />
      {created ? <Link to={'/tarefas/' + created}>Abrir a tarefa criada</Link> : <Button kind="primary" busy={create.isPending} onClick={() => create.mutate(undefined)}>Criar tarefa</Button>}
    </div>
  )
}

/** Só parágrafos, listas e negrito: nada que o modelo escreva vira endereço, imagem ou HTML. */
function Plain({ text }: { text: string }) {
  const blocks: { list: boolean; lines: string[] }[] = []
  for (const line of text.split('\n').map((l) => l.trim())) {
    if (!line) continue
    const item = /^(?:[-*•]|\d+[.)])\s+(.*)/.exec(line)
    if (item && blocks.at(-1)?.list) blocks.at(-1)!.lines.push(item[1]!)
    else blocks.push({ list: !!item, lines: [item ? item[1]! : line] })
  }
  const rich = (line: string): ReactNode[] => line.split(/\*\*(.+?)\*\*/).map((part, i) => (i % 2 ? <b key={i}>{part}</b> : part))
  return <>{blocks.map((b, i) => (b.list ? <ul key={i}>{b.lines.map((l, j) => <li key={j}>{rich(l)}</li>)}</ul> : <p key={i}>{rich(b.lines[0]!)}</p>))}</>
}
