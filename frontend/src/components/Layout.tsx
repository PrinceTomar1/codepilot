import { useEffect, useState, type ReactNode } from 'react'
import Sidebar from './Sidebar'
import { cx } from '../lib/utils'

/**
 * The app frame: the sidebar beside the page. Below Tailwind's `md` width (phones) the sidebar
 * would leave the page a 134px strip, so there it slides in over the page from a menu button.
 */
export default function Layout({ children }: { children: ReactNode }) {
  const [menuOpen, setMenuOpen] = useState(false)

  useEffect(() => {
    if (!menuOpen) return
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setMenuOpen(false)
    }
    window.addEventListener('keydown', closeOnEscape)
    return () => window.removeEventListener('keydown', closeOnEscape)
  }, [menuOpen])

  return (
    // dvh, not vh: on phones 100vh includes the area behind the browser's toolbar, which would hide
    // the question box at the bottom of the Ask tab.
    <div className="flex h-dvh w-full flex-col overflow-hidden bg-slate-950 md:flex-row">
      <header className="flex items-center gap-2 border-b border-slate-800 px-3 py-2 md:hidden">
        <button
          type="button"
          aria-label="Open menu"
          aria-expanded={menuOpen}
          onClick={() => setMenuOpen(true)}
          className="rounded-md p-2 text-slate-300 hover:bg-slate-800"
        >
          <svg
            xmlns="http://www.w3.org/2000/svg"
            viewBox="0 0 20 20"
            fill="currentColor"
            className="h-5 w-5"
            aria-hidden
          >
            <path
              fillRule="evenodd"
              d="M2 4.75A.75.75 0 012.75 4h14.5a.75.75 0 010 1.5H2.75A.75.75 0 012 4.75zM2 10a.75.75 0 01.75-.75h14.5a.75.75 0 010 1.5H2.75A.75.75 0 012 10zm0 5.25a.75.75 0 01.75-.75h14.5a.75.75 0 010 1.5H2.75a.75.75 0 01-.75-.75z"
              clipRule="evenodd"
            />
          </svg>
        </button>
        <span className="text-base font-semibold tracking-tight text-slate-100">🧭 CodePilot</span>
      </header>

      {menuOpen && (
        <button
          type="button"
          aria-label="Close menu"
          onClick={() => setMenuOpen(false)}
          className="fixed inset-0 z-30 bg-black/60 md:hidden"
        />
      )}
      {/* invisible, not only off-screen, while closed: its links must not take keyboard focus. */}
      <div
        className={cx(
          'fixed inset-y-0 left-0 z-40 transition-transform md:visible md:static md:z-auto md:translate-x-0',
          menuOpen ? 'translate-x-0' : 'invisible -translate-x-full',
        )}
      >
        <Sidebar onNavigate={() => setMenuOpen(false)} />
      </div>

      <main className="min-h-0 min-w-0 flex-1 overflow-y-auto">{children}</main>
    </div>
  )
}
