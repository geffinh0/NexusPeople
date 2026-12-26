import { Link } from 'react-router'
import { useApi, useCan, useSession, useStructure, type Source } from '../api'
import { ago, METHOD, plural } from '../format'
import { Loaded, PageHead, SourceTag } from '../ui'

interface Counts { active: number; onLeave: number; terminated: number; conflicts: number; incomplete: number }

export function Overview() {
  const can = useCan()
  const { data: session } = useSession()
  const counts = useApi<Counts>('/overview')
  const sources = useApi<Source[]>('/sources', can('SOURCES_VIEW'))
  const stale = sources.data?.filter((s) => s.active && s.stale) ?? []
  return (
    <>
      <PageHead title="Visão geral" lead={session?.scoped ? 'Números dos departamentos e unidades a que você tem acesso.' : undefined} />
      <Loaded query={counts}>
        {(c) => (
          <>
            <section aria-label="Quadro de pessoal" className="headline">
              <Link to="/pessoas?status=ACTIVE" className="headline-main"><b>{c.active.toLocaleString('pt-BR')}</b><span>{c.active === 1 ? 'colaborador ativo' : 'colaboradores ativos'}</span></Link>
              <Link to="/pessoas?status=ON_LEAVE"><b>{c.onLeave.toLocaleString('pt-BR')}</b><span>{c.onLeave === 1 ? 'afastado' : 'afastados'}</span></Link>
              <Link to="/pessoas?status=TERMINATED"><b>{c.terminated.toLocaleString('pt-BR')}</b><span>{c.terminated === 1 ? 'desligado' : 'desligados'}</span></Link>
            </section>
            {c.active + c.onLeave + c.terminated === 0 && !session?.scoped ? <FirstSteps sources={sources.data} /> : (
              <section>
                <h2>Precisa de atenção</h2>
                {c.conflicts + c.incomplete + stale.length === 0 ? <p className="calm">Nenhuma divergência, cadastro incompleto ou fonte desatualizada.</p> : (
                  <ul className="attention">
                    {c.conflicts > 0 && <li><Link to="/pessoas?conflicts=true"><b>{plural(c.conflicts, 'colaborador com divergência', 'colaboradores com divergência')}</b><span>As fontes informam valores diferentes e falta decidir qual vale.</span></Link></li>}
                    {c.incomplete > 0 && <li><Link to="/pessoas?incomplete=true"><b>{plural(c.incomplete, 'cadastro incompleto', 'cadastros incompletos')}</b><span>Falta CPF, admissão, unidade, departamento ou cargo.</span></Link></li>}
                    {stale.map((s) => <li key={s.id}><Link to="/integracoes"><b>{s.name} está desatualizada</b><span>Último recebimento {ago(s.lastReceivedAt!)}; o esperado é a cada {plural(s.freshnessDays!, 'dia', 'dias')}.</span></Link></li>)}
                  </ul>
                )}
              </section>
            )}
          </>
        )}
      </Loaded>
      {can('SOURCES_VIEW') && (
        <section>
          <h2>De onde vêm os dados</h2>
          <Loaded query={sources}>
            {(list) => (
              <ul className="feeds">
                {list.filter((s) => s.active).map((s) => (
                  <li key={s.id}>
                    <SourceTag id={s.id} name={s.name} />
                    <span>{METHOD[s.method]}</span>
                    <span><Link to={'/pessoas?source=' + s.id}>{plural(s.people, 'colaborador', 'colaboradores')}</Link></span>
                    <span className={s.stale ? 'late' : ''}>{s.lastReceivedAt ? `Recebido ${ago(s.lastReceivedAt)}` : 'Nada recebido ainda'}</span>
                  </li>
                ))}
              </ul>
            )}
          </Loaded>
        </section>
      )}
    </>
  )
}

function FirstSteps({ sources }: { sources?: Source[] }) {
  const can = useCan()
  const { data } = useStructure()
  const steps: [boolean, boolean, string, string, string][] = [
    [can('ORG_MANAGE'), !!data && data.DEPARTMENTS.length > 0, '/administracao/estrutura', 'Cadastre a estrutura', 'Unidades, departamentos, cargos e centros de custo.'],
    [can('SOURCES_MANAGE'), !!sources?.some((s) => !s.builtin), '/integracoes', 'Registre os sistemas que a empresa já usa', 'Folha, ponto, benefícios: cada um é uma fonte de dados.'],
    [can('SOURCES_MANAGE'), false, '/integracoes/oficiais', 'Diga qual fonte manda em cada campo', 'Quando dois sistemas discordarem, a fonte oficial prevalece.'],
    [can('IMPORTS_RUN'), false, '/integracoes/importacoes', 'Importe a primeira planilha', 'Uma exportação da folha é o melhor começo.'],
  ]
  return (
    <section>
      <h2>Para começar</h2>
      <ol className="steps">
        {steps.filter(([allowed]) => allowed).map(([, done, to, title, text]) => (
          <li key={to} className={done ? 'done' : ''}><Link to={to}><b>{title}</b><span>{done ? 'Feito' : text}</span></Link></li>
        ))}
      </ol>
    </section>
  )
}
