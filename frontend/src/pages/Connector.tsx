import { useForm } from 'react-hook-form'
import { Link, useNavigate, useParams } from 'react-router'
import { api, useApi, useCan, useSave, type Source } from '../api'
import { ago, formatDateTime, plural } from '../format'
import { Button, Empty, ErrorNote, Input, Loaded, PageHead, Select, SourceTag, Status } from '../ui'

interface Config { url: string; listPath: string; auth: string; authName: string; tokenUrl: string; scope: string; paging: string; pageParam: string; firstPage: number; nextPath: string }
interface Run { id: string; automatic: boolean; status: 'RUNNING' | 'DONE' | 'REVIEW' | 'FAILED'; startedAt: string; finishedAt: string | null; records: number | null; error: string | null; importId: string | null }
interface Connector { config: Config; hasSecret: boolean; everyHours: number | null; runHour: number; nextRunAt: string | null; responsible: string | null; mapped: boolean; runs: Run[] }

const AUTH: [string, string][] = [['NONE', 'Sem credencial'], ['BEARER', 'Token (Bearer)'], ['HEADER', 'Chave em um cabeçalho'], ['BASIC', 'Usuário e senha'], ['OAUTH', 'OAuth 2 (client credentials)']]
const PAGING: [string, string][] = [['NONE', 'Vem tudo de uma vez'], ['PAGE', 'Número da página'], ['NEXT', 'A resposta indica a próxima página']]
const EVERY: [string, string][] = [['1', 'A cada hora'], ['6', 'A cada 6 horas'], ['12', 'A cada 12 horas'], ['24', 'Todo dia'], ['168', 'Toda semana']]
const RUN = { RUNNING: 'Em andamento', DONE: 'Concluída', REVIEW: 'Para conferir', FAILED: 'Falhou' }

export function ConnectorPage() {
  const { source } = useParams()
  const base = `/sources/${source}/connector`
  const sources = useApi<Source[]>('/sources')
  const query = useApi<{ connector: Connector | null }>(base)
  const src = sources.data?.find((s) => s.id === source)
  return (
    <>
      <Link className="back" to="/integracoes">← Fontes de dados</Link>
      <PageHead title="Conexão por API" lead={src && <SourceTag id={src.id} name={src.name} />} />
      <Loaded query={query}>
        {({ connector }) => (
          <>
            {connector && <Actions base={base} c={connector} />}
            <ConnectorForm key={connector ? 'edit' : 'new'} base={base} c={connector} />
            {connector && <History runs={connector.runs} />}
          </>
        )}
      </Loaded>
    </>
  )
}

function Actions({ base, c }: { base: string; c: Connector }) {
  const can = useCan()
  const navigate = useNavigate()
  const test = useSave(() => api<{ records: number; columns: string[] }>('POST', base + '/test'))
  const sync = useSave((review: boolean) => api<{ importId: string; review: boolean }>('POST', `${base}/sync?review=${review}`), undefined, ({ importId }) => navigate('/integracoes/importacoes/' + importId))
  const busy = test.isPending || sync.isPending
  return (
    <section className="panel">
      <div className="actions">
        <Button busy={test.isPending} disabled={busy} onClick={() => { sync.reset(); test.mutate(undefined) }}>Testar conexão</Button>
        {can('IMPORTS_RUN') && <Button kind={c.mapped ? 'plain' : 'primary'} busy={sync.isPending && sync.variables} disabled={busy} onClick={() => { test.reset(); sync.mutate(true) }}>Buscar e conferir</Button>}
        {can('IMPORTS_RUN') && c.mapped && <Button kind="primary" busy={sync.isPending && !sync.variables} disabled={busy} onClick={() => { test.reset(); sync.mutate(false) }}>Buscar e gravar</Button>}
      </div>
      <p className="muted">{c.mapped ? 'Buscar e gravar usa o mapeamento guardado. O que ficar em dúvida não entra e aparece no resultado.' : 'Na primeira busca, você diz o que é cada coluna, como em uma planilha. Depois disso dá para agendar.'}</p>
      <ErrorNote error={test.error ?? sync.error} />
      {test.data && <p className="note" role="status">{test.data.records === 0 ? 'Conectou, mas a API não devolveu nenhum registro.' : <>Conectou. {plural(test.data.records, 'registro', 'registros')} na primeira página, com as colunas: {test.data.columns.join(', ')}.</>}</p>}
    </section>
  )
}

function ConnectorForm({ base, c }: { base: string; c: Connector | null }) {
  const empty: Config = { url: '', listPath: '', auth: 'BEARER', authName: '', tokenUrl: '', scope: '', paging: 'NONE', pageParam: '', firstPage: 1, nextPath: '' }
  const form = useForm({ defaultValues: { ...(c?.config ?? empty), secret: '', everyHours: c?.everyHours?.toString() ?? '', runHour: String(c?.runHour ?? 5) } })
  type Values = Config & { secret: string; everyHours: string; runHour: string }
  const save = useSave(({ secret, everyHours, runHour, ...config }: Values) => api('PUT', base, { config: { ...config, firstPage: Number(config.firstPage) }, secret: secret || null, everyHours: everyHours ? Number(everyHours) : null, runHour: Number(runHour) }), 'Conexão salva.', () => form.setValue('secret', ''))
  const remove = useSave(() => api('DELETE', base), 'Conexão removida.')
  const auth = form.watch('auth'), paging = form.watch('paging'), every = form.watch('everyHours')
  return (
    <form className="panel" onSubmit={form.handleSubmit((v) => save.mutate(v))}>
      <h2>Onde buscar</h2>
      <Input label="Endereço" type="url" required placeholder="https://api.sistema.com.br/v1/colaboradores" hint="Pode incluir filtros. Não coloque chaves de acesso aqui." {...form.register('url')} />
      <Input label="Caminho até a lista" placeholder="data.items" hint="Só se a resposta tiver mais de uma lista." {...form.register('listPath')} />
      <h2>Acesso</h2>
      <div className="grid">
        <Select label="Tipo de credencial" options={AUTH} {...form.register('auth')} />
        {auth === 'OAUTH' && <Input label="Endereço do token" type="url" required {...form.register('tokenUrl')} />}
        {(auth === 'HEADER' || auth === 'BASIC' || auth === 'OAUTH') && <Input label={{ HEADER: 'Nome do cabeçalho', BASIC: 'Usuário', OAUTH: 'Client ID' }[auth]} required autoComplete="off" {...form.register('authName')} />}
        {auth !== 'NONE' && <Input label={{ BEARER: 'Token', HEADER: 'Chave', BASIC: 'Senha', OAUTH: 'Client secret' }[auth]!} type="password" autoComplete="new-password" required={!c?.hasSecret} hint={c?.hasSecret ? 'Já guardada. Preencha só para trocar.' : 'Fica cifrada e não é mostrada de novo.'} {...form.register('secret')} />}
        {auth === 'OAUTH' && <Input label="Escopo" {...form.register('scope')} />}
      </div>
      <h2>Páginas</h2>
      <div className="grid">
        <Select label="Como a API divide os registros" options={PAGING} hint={paging === 'NONE' ? 'Se a API entrega por páginas, só a primeira virá.' : undefined} {...form.register('paging')} />
        {paging === 'PAGE' && <><Input label="Parâmetro da página" required placeholder="page" {...form.register('pageParam')} /><Input label="Primeira página" type="number" min={0} required {...form.register('firstPage')} /></>}
        {paging === 'NEXT' && <><Input label="Onde está a próxima página" required placeholder="paging.next" {...form.register('nextPath')} /><Input label="Parâmetro do cursor" hint="Vazio se a API devolve o endereço inteiro." {...form.register('pageParam')} /></>}
      </div>
      <h2>Agendamento</h2>
      <div className="grid">
        <Select label="Buscar e gravar sozinho" empty="Não, só quando eu pedir" options={EVERY} disabled={!c?.mapped} hint={c?.mapped ? undefined : 'Disponível depois da primeira busca conferida.'} {...form.register('everyHours')} />
        {(every === '24' || every === '168') && <Select label="Horário" options={Array.from({ length: 24 }, (_, h) => [String(h), `${String(h).padStart(2, '0')}:00`])} {...form.register('runHour')} />}
      </div>
      {c?.everyHours && <p className="muted">{c.nextRunAt ? `Próxima busca em ${formatDateTime(c.nextRunAt)}, com o acesso de ${c.responsible ?? 'quem salvou'}.` : 'Parada. Salve a conexão para retomar com o seu acesso.'}</p>}
      <ErrorNote error={save.error ?? remove.error} />
      <div className="form-actions">
        <Button type="submit" kind="primary" busy={save.isPending}>Salvar conexão</Button>
        {c && <Button kind="danger" busy={remove.isPending} onClick={() => confirm('Remover a conexão, a credencial e o histórico de buscas? Os dados já recebidos ficam.') && remove.mutate(undefined)}>Remover</Button>}
      </div>
    </form>
  )
}

function History({ runs }: { runs: Run[] }) {
  return (
    <section className="runs">
      <h2>Buscas</h2>
      {runs.length === 0 ? <Empty title="Nenhuma busca ainda" /> : (
        <div className="table-wrap"><table>
          <thead><tr><th>Quando</th><th>Início</th><th>Registros</th><th>Situação</th><th>Resultado</th></tr></thead>
          <tbody>{runs.map((r) => (
            <tr key={r.id}><td title={formatDateTime(r.startedAt)}>{ago(r.startedAt)}</td><td>{r.automatic ? 'Automático' : 'Manual'}</td><td>{r.records?.toLocaleString('pt-BR') ?? '—'}</td>
              <td><Status tone={r.status === 'FAILED' ? 'warn' : r.status === 'DONE' ? 'ok' : 'off'}>{RUN[r.status]}</Status></td>
              <td>{r.error ?? (r.importId ? <Link to={'/integracoes/importacoes/' + r.importId}>Ver importação</Link> : '—')}</td></tr>
          ))}</tbody>
        </table></div>
      )}
    </section>
  )
}
