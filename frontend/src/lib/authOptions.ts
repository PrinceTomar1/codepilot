import { useEffect, useState } from 'react'
import { getAuthOptions } from '../api/auth'
import type { AuthOptions } from '../types'

let cached: Promise<AuthOptions> | null = null

async function loadWithRetry(): Promise<AuthOptions> {
  // A free host may still be waking the backend: retry for a while before giving up.
  for (let attempt = 1; ; attempt++) {
    try {
      return await getAuthOptions()
    } catch (err) {
      if (attempt >= 6) throw err
      await new Promise((resolve) => setTimeout(resolve, 5000))
    }
  }
}

/**
 * The sign-in methods this deployment supports, loaded once per page load. null until known, so
 * pages show only the always-available password form rather than links that might not work.
 */
export function useAuthOptions(): AuthOptions | null {
  const [options, setOptions] = useState<AuthOptions | null>(null)

  useEffect(() => {
    let active = true
    cached ??= loadWithRetry().catch((err) => {
      cached = null
      throw err
    })
    cached
      .then((loaded) => {
        if (active) setOptions(loaded)
      })
      .catch(() => {
        // Leave it null: the optional methods simply stay hidden.
      })
    return () => {
      active = false
    }
  }, [])

  return options
}

/** Test helper: forget the cached response. */
export function resetAuthOptionsCache(): void {
  cached = null
}
