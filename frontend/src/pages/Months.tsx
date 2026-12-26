import { api, useApi, useCan, useSave, useSession } from '../api'
import { formatDateTime, today } from '../format'
import { Button, Empty, ErrorNote, Loaded, PageHead } from '../ui'

interface Month {
  month: string; headcount: number; hires: number; terminations: number; closedBy: string | null; closedAt: string
  payroll: { total: number | null; people: number; withoutSalary: number; estimated: number | null } | null
}

const name = (month: string) => new Date(month.slice(0, 7) + '-15T12:00').toLocaleDateString('pt-BR', { month: 'long', year: 'numeric' })
const reais = (v: number) => v.toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' })
const change = (v: number, format: (v: number) => string) => (v === 0 ? 'Sem variação' : `${v > 0 ? '+' : '−'}${format(Math.abs(v))}`)

function previous(month: string) {
  const [y, m] = month.split('-').map(Number) as [number, number]
  return m === 1 ? `${y - 1}-12` : `${y}-${String(m - 1).padStart(2, '0')}`
}

/** Retrato de cada mês, para comparar um com o outro. */
export function Months() {
  const can = useCan()
  const scoped = useSession().data?.scoped
  const query = useApi<Month[]>('/months', !scoped)
  const close = useSave((month: string) => api('POST', '/months', { month }), 'Mês fechado.')
  const now = today().slice(0, 7)
  if (scoped) return <Empty title="O fechamento é da empresa toda"><p>O seu acesso é restrito a alguns departamentos ou unidades.</p></Empty>
  return (
    <>
      <PageHead title="Fechamento do mês" lead="Guarda o quadro do fim do mês e o total dos salários que valiam nele, para comparar os meses. Reajuste informado depois não entra. Correções posteriores no cadastro não mudam o que foi guardado: feche de novo para atualizar.">
        {can('PAYROLL_TOTALS') && [previous(now), now].map((m) => <Button key={m} busy={close.isPending} onClick={() => {
          const closed = query.data?.some((x) => x.month.startsWith(m))
          if (!closed || confirm(`${name(m)} já foi fechado. Calcular de novo, com o cadastro de agora?`)) close.mutate(m)
        }}>Fechar {name(m)}</Button>)}
      </PageHead>
      <ErrorNote error={close.error} />
      <Loaded query={query}>
        {(list) => list.length === 0 ? <Empty title="Nenhum mês fechado ainda"><p>Feche o mês depois de importar a folha e conferir as pendências.</p></Empty> : (
          <div className="table-wrap"><table>
            <thead><tr><th>Mês</th><th>Colaboradores no fim</th><th>Admissões</th><th>Desligamentos</th>{can('PAYROLL_TOTALS') && <th>Total de salários</th>}<th>Fechado</th></tr></thead>
            <tbody>{list.map((m) => {
              const before = list.find((x) => x.month.startsWith(previous(m.month)))
              return (
                <tr key={m.month}>
                  <td><b>{name(m.month)}</b></td>
                  <td>{m.headcount.toLocaleString('pt-BR')}{before && <small>{change(m.headcount - before.headcount, String)}</small>}</td><td>{m.hires}</td><td>{m.terminations}</td>
                  {can('PAYROLL_TOTALS') && <td>{m.payroll?.total == null ? '—' : reais(m.payroll.total)}
                    {m.payroll?.total != null && before?.payroll?.total != null && <small>{change(m.payroll.total - before.payroll.total, reais)}</small>}
                    {!!m.payroll?.withoutSalary && <small className="late">{m.payroll.withoutSalary} sem salário informado</small>}
                    {!!m.payroll?.estimated && <small title="O primeiro salário informado delas veio depois deste mês">{m.payroll.estimated} com o salário informado depois</small>}
                    {m.payroll && m.payroll.estimated === null && <small>Salários do dia do fechamento</small>}</td>}
                  <td>{formatDateTime(m.closedAt)}<small>{m.closedBy}</small></td>
                </tr>
              )
            })}</tbody>
          </table></div>
        )}
      </Loaded>
    </>
  )
}
