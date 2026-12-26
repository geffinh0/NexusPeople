import { ChevronsLeft, ChevronsRight, LogOut, Moon, Search, Sun, UserRound, Wind } from 'lucide-react'
import { AnimatePresence } from 'motion/react'
import * as m from 'motion/react-m'
import { useEffect, useState } from 'react'
import { Link, Outlet, useLocation } from 'react-router'
import { api, type Session } from './api'
import { forgetDrafts } from './draft'
import { Avatar } from './botany'
import { DURATION, EASE, SPRING, useReveal } from './motion'
import { useAreas, type Area } from './nav'
import { Palette } from './Palette'
import { useInbox } from './pages/Tasks'
import { setPrefs, usePrefs } from './prefs'
import { Logo } from './ui'

const mac = /Mac|iPhone|iPad/.test(navigator.platform)
export const KEY = mac ? '⌘' : 'Ctrl'

/** Item mais específico cujo endereço combina com a página. */
const current = (items: [string, string][], path: string) => items.map(([to]) => to).filter((to) => path === to || path.startsWith(to + '/')).sort((a, b) => b.length - a.length)[0]

export function Shell({ session }: { session: Session }) {
  const { pathname, key } = useLocation()
  const prefs = usePrefs()
  const areas = useAreas()
  const [open, setOpen] = useState(false)
  const [searching, setSearching] = useState(false)
  const page = useReveal(pathname)
  const unread = useInbox(!!session.tenantId).data?.unread ?? 0
  useEffect(() => setOpen(false), [key])
  useEffect(() => {
    const press = (e: KeyboardEvent) => {
      if (!(e.ctrlKey || e.metaKey) || e.shiftKey || e.altKey) return
      const k = e.key.toLowerCase()
      if (k === 'k' && !document.querySelector('dialog[open]')) { e.preventDefault(); setSearching(true) }
    }
    addEventListener('keydown', press)
    return () => removeEventListener('keydown', press)
  }, [])

  /** Recarrega tudo: nada do acesso anterior pode ficar na memória da página. */
  const reset = () => location.assign('/')
  const compact = prefs.compact && !open
  const group = (title: string, list: Area[]) => list.length > 0 && (
    <div className="group">
      <h2>{title}</h2>
      <ul>
        {list.map((a) => {
          const active = a.match.test(pathname), Icon = a.icon, here = active ? current(a.items, pathname) : undefined
          return (
            <li key={a.label}>
              <Link to={a.to} className={active ? 'area active' : 'area'} aria-current={active && !here ? 'page' : undefined} data-tip={a.label}>
                {active && <m.i layoutId="aqui" className="here" transition={SPRING} />}
                <Icon size={19} strokeWidth={1.6} aria-hidden="true" /><span>{a.label}</span>
                {a.to === '/avisos' && unread > 0 && <em className="badge" aria-label={`${unread} não lidos`}>{unread}</em>}
              </Link>
              <AnimatePresence initial={false}>
                {active && a.items.length > 1 && !compact && (
                  <m.ul className="stem" initial={{ height: 0, opacity: 0 }} animate={{ height: 'auto', opacity: 1 }} exit={{ height: 0, opacity: 0, transition: { duration: DURATION.fast, ease: EASE.exit } }} transition={{ duration: DURATION.normal, ease: EASE.standard }}>
                    {a.items.map(([to, label]) => <li key={to}><Link to={to} aria-current={to === here ? 'page' : undefined}>{label}</Link></li>)}
                  </m.ul>
                )}
              </AnimatePresence>
            </li>
          )
        })}
      </ul>
    </div>
  )

  return (
    <div className={compact ? 'shell compact' : 'shell'}>
      <a className="skip" href="#conteudo">Ir para o conteúdo</a>
      <aside className={open ? 'rail open' : 'rail'}>
        <div className="rail-top">
          <Link to="/" aria-label="Início"><Logo /></Link>
          <button type="button" className="icon fold" aria-label={prefs.compact ? 'Expandir menu' : 'Recolher menu'} data-tip={prefs.compact ? 'Expandir menu' : undefined} onClick={() => setPrefs({ compact: !prefs.compact })}>{prefs.compact ? <ChevronsRight size={18} /> : <ChevronsLeft size={18} />}</button>
          <button type="button" className="icon seek" aria-label="Buscar" onClick={() => setSearching(true)}><Search size={19} /></button>
          <button type="button" className="menu" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? 'Fechar' : 'Menu'}{!open && unread > 0 && <span className="badge" aria-label={`${unread} avisos não lidos`}>{unread}</span>}</button>
        </div>
        <div className="rail-body">
          <button type="button" className="search" onClick={() => setSearching(true)} data-tip="Buscar"><Search size={17} strokeWidth={1.7} aria-hidden="true" /><span>Buscar ou ir para…</span><kbd>{KEY} K</kbd></button>
          {session.companies.length > 0 && (
            <label className="company">
              <span>Empresa</span>
              {session.companies.length === 1 && session.tenantId ? <b>{session.companies[0]!.company}</b> : (
                <select value={session.tenantId ?? ''} onChange={(e) => api('PUT', '/session/company', { tenantId: e.target.value }).then(reset)}>
                  {!session.tenantId && <option value="">Escolha…</option>}
                  {session.companies.map((c) => <option key={c.tenantId} value={c.tenantId}>{c.company}</option>)}
                </select>
              )}
            </label>
          )}
          <nav aria-label="Principal">{group('Trabalho', areas.work)}{group('Sistema', areas.system)}</nav>
          <div className="me">
            <Link to="/conta" className="who" data-tip="Minha conta"><Avatar id={session.user!.email} name={session.user!.name} /><span><b>{session.user!.name}</b><small>{session.roleName ?? (session.user!.platformAdmin ? 'Administrador geral' : '')}{session.scoped && ', acesso restrito'}</small></span></Link>
            <div className="tools">
              <Link to="/conta" className="icon" aria-label="Minha conta" title="Minha conta"><UserRound size={17} /></Link>
              <button type="button" className="icon" title={prefs.theme === 'noite' ? 'Usar cores claras' : 'Usar cores escuras'} aria-label={prefs.theme === 'noite' ? 'Usar cores claras' : 'Usar cores escuras'} onClick={() => setPrefs({ theme: prefs.theme === 'noite' ? 'dia' : 'noite' })}>{prefs.theme === 'noite' ? <Sun size={17} /> : <Moon size={17} />}</button>
              <button type="button" className="icon" title="Menos movimento" aria-label="Menos movimento" aria-pressed={prefs.motion === 'reduzido'} onClick={() => setPrefs({ motion: prefs.motion === 'reduzido' ? 'completo' : 'reduzido' })}><Wind size={17} /></button>
              <button type="button" className="icon" title="Sair" aria-label="Sair" onClick={() => api('DELETE', '/session').then(() => { forgetDrafts(); reset() })}><LogOut size={17} /></button>
            </div>
          </div>
        </div>
      </aside>
      <main id="conteudo" ref={page}><Outlet /></main>
      {searching && <Palette areas={[...areas.work, ...areas.system]} onClose={() => setSearching(false)} />}
    </div>
  )
}
