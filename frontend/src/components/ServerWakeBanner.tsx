import { useEffect, useState } from 'react'
import { baseURL } from '../api/client'
import { apiOrigin, waitUntilHealthy, wakeService } from '../lib/serverWarmup'

type State = 'checking' | 'waking' | 'ready' | 'unreachable'

/** How long the API may take before we tell the visitor it's starting up. */
export const SLOW_AFTER_MS = 2500

/**
 * Wakes the backend (and the AI service, if its URL is configured) as soon as the app loads, and
 * explains the delay if the backend was asleep -- so a slow first request on a free host reads as
 * "starting up", not "broken".
 */
export default function ServerWakeBanner() {
  const [state, setState] = useState<State>('checking')

  useEffect(() => {
    const controller = new AbortController()
    wakeService(import.meta.env.VITE_AI_SERVICE_URL)
    const slowTimer = setTimeout(() => setState((s) => (s === 'checking' ? 'waking' : s)), SLOW_AFTER_MS)

    waitUntilHealthy(`${apiOrigin(baseURL)}/actuator/health`, { signal: controller.signal }).then((healthy) => {
      if (!controller.signal.aborted) setState(healthy ? 'ready' : 'unreachable')
    })

    return () => {
      controller.abort()
      clearTimeout(slowTimer)
    }
  }, [])

  if (state === 'waking') {
    return (
      <div
        role="status"
        className="fixed inset-x-0 top-0 z-50 flex items-center justify-center gap-3 border-b border-amber-500/30 bg-amber-950/90 px-4 py-2 text-sm text-amber-100 backdrop-blur"
      >
        <span className="h-3 w-3 animate-spin rounded-full border-2 border-amber-300/40 border-t-amber-200" />
        <span>
          Starting the server. CodePilot runs on a free host that sleeps when idle, so the first request can
          take up to a minute.
        </span>
      </div>
    )
  }

  if (state === 'unreachable') {
    return (
      <div
        role="alert"
        className="fixed inset-x-0 top-0 z-50 border-b border-red-500/30 bg-red-950/90 px-4 py-2 text-center text-sm text-red-100"
      >
        The server isn&apos;t responding right now. Please refresh in a minute.
      </div>
    )
  }

  return null
}
