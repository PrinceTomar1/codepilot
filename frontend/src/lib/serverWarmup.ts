/**
 * Free hosting tiers (e.g. Render's) stop idle services and start them again on the next request,
 * which takes up to a minute. Pinging the services as soon as the page loads starts that wake-up
 * while the visitor is still reading the sign-in page, instead of on their first real action.
 */

/** `https://api.example.com/api` -> `https://api.example.com` (health lives outside /api). */
export function apiOrigin(apiBaseUrl: string): string {
  return apiBaseUrl.replace(/\/+$/, '').replace(/\/api$/, '')
}

/** Fire-and-forget wake-up for a service we never read from directly (e.g. the AI service). */
export function wakeService(url: string | undefined): void {
  if (!url) return
  fetch(`${url.replace(/\/+$/, '')}/health`, { mode: 'no-cors', cache: 'no-store' }).catch(() => {
    // Best effort only: the backend wakes it on its own too.
  })
}

export interface WaitOptions {
  intervalMs?: number
  timeoutMs?: number
  signal?: AbortSignal
  sleep?: (ms: number) => Promise<void>
  now?: () => number
}

const defaultSleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms))

/**
 * Polls `healthUrl` until it answers 2xx (true) or `timeoutMs` passes (false). A single request
 * may itself take a while: a sleeping host holds it open until the service is up.
 */
export async function waitUntilHealthy(healthUrl: string, options: WaitOptions = {}): Promise<boolean> {
  const { intervalMs = 3000, timeoutMs = 180_000, signal, sleep = defaultSleep, now = Date.now } = options
  const deadline = now() + timeoutMs
  while (!signal?.aborted) {
    try {
      const response = await fetch(healthUrl, { cache: 'no-store', signal })
      if (response.ok) return true
    } catch {
      // Not up yet (or the host returned an error page without CORS headers) -- keep trying.
    }
    if (now() + intervalMs > deadline) return false
    await sleep(intervalMs)
  }
  return false
}
