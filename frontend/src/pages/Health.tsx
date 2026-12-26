import { Link } from 'react-router'
import { useApi, useCan } from '../api'
import { ago, formatDateTime, METHOD, plural } from '../format'
import { Empty, Loaded, PageHead, SourceTag, Status } from '../ui'

type State = 'FAILING' | 'STOPPED' | 'STALE' | 'REVIEW' | 'NEVER' | 'OK' | 'PAUSED'
interface Health {
  id: string; name: string; method: string; state: State; lastReceivedAt: string | null; freshnessDays: number | null; everyHours: number | null; nextRunAt: string | null
  runAt: string | null; error: string | null; importId: string | null; importFile: string | null; importAt: string | null; importLeft: number
}
const STATE: Record<State, [string, 'ok' | 'warn' | 'off']> = {
  FAILING: ['Falhando', 'warn'], STOPPED: ['Parada', 'warn'], STALE: ['Atrasada', 'warn'], REVIEW: ['Com pendências', 'warn'], NEVER: ['Nada recebido', 'off'], OK: ['Em dia', 'ok'], PAUSED: ['Pausada', 'off'],
}

/** Todas as integrações de uma vez: primeiro as que precisam de alguém. */
export function IntegrationHealth() {
  const can = useCan()
  return (
    <>
      <PageHead title="Saúde das integrações" lead="O que chegou, o que falhou e quando vem a próxima. As que precisam de atenção vêm primeiro." />
      <Loaded query={useApi<Health[]>('/integrations/health')}>
        {(list) => {
          const bad = list.filter((h) => STATE[h.state][1] === 'warn').length
          return list.length === 0 ? <Empty title="Nenhuma fonte registrada" /> : <>
            <p className="count">{bad === 0 ? 'Nada precisa de atenção.' : `${plural(bad, 'fonte precisa', 'fontes precisam')} de atenção`}</p>
            <div className="table-wrap"><table>
              <thead><tr><th>Fonte</th><th>Situação</th><th>Último recebimento</th><th>Última importação</th><th>Próxima busca</th></tr></thead>
              <tbody>{list.map((h) => (
                <tr key={h.id}>
                  <td>{can('SOURCES_MANAGE') && h.method === 'API' ? <Link to={'/integracoes/conexao/' + h.id}><SourceTag id={h.id} name={h.name} /></Link> : <SourceTag id={h.id} name={h.name} />}<small>{METHOD[h.method]}</small></td>
                  <td><Status tone={STATE[h.state][1]}>{STATE[h.state][0]}</Status>
                    {h.state === 'FAILING' && <small className="late">{h.error ?? 'A última busca não funcionou.'}{h.runAt && ` (${ago(h.runAt)})`}</small>}
                    {h.state === 'STOPPED' && <small className="late">Salve a conexão de novo para voltar a buscar.</small>}</td>
                  <td>{h.lastReceivedAt ? <span title={formatDateTime(h.lastReceivedAt)}>{ago(h.lastReceivedAt)}</span> : '—'}{h.freshnessDays && <small className={h.state === 'STALE' ? 'late' : ''}>Esperado a cada {plural(h.freshnessDays, 'dia', 'dias')}</small>}</td>
                  <td>{h.importId ? <><Link to={'/integracoes/importacoes/' + h.importId}>{h.importFile}</Link><small className={h.importLeft > 0 ? 'late' : ''}>{ago(h.importAt!)}{h.importLeft > 0 && ` · ${plural(h.importLeft, 'linha ficou', 'linhas ficaram')} de fora`}</small></> : '—'}</td>
                  <td>{h.nextRunAt ? formatDateTime(h.nextRunAt) : h.everyHours ? 'Parada' : 'Só quando alguém envia'}</td>
                </tr>))}</tbody>
            </table></div></>
        }}
      </Loaded>
    </>
  )
}
