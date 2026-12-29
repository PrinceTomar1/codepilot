import { afterEach, describe, expect, it, vi } from 'vitest'
import { apiOrigin, waitUntilHealthy, wakeService } from './serverWarmup'

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('apiOrigin', () => {
  it('strips the /api suffix and trailing slashes', () => {
    expect(apiOrigin('https://api.example.com/api')).toBe('https://api.example.com')
    expect(apiOrigin('https://api.example.com/api/')).toBe('https://api.example.com')
    expect(apiOrigin('http://localhost:8080/api')).toBe('http://localhost:8080')
    expect(apiOrigin('https://api.example.com')).toBe('https://api.example.com')
  })
})

describe('waitUntilHealthy', () => {
  // A fake clock: sleeping advances `now` instead of waiting.
  function fakeClock() {
    let t = 0
    return { now: () => t, sleep: async (ms: number) => void (t += ms) }
  }

  it('keeps polling through failures until the service answers 2xx', async () => {
    const fetchMock = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('Failed to fetch'))
      .mockResolvedValueOnce(new Response('', { status: 503 }))
      .mockResolvedValueOnce(new Response('{"status":"UP"}', { status: 200 }))
    vi.stubGlobal('fetch', fetchMock)

    const healthy = await waitUntilHealthy('https://api.example.com/actuator/health', { ...fakeClock() })

    expect(healthy).toBe(true)
    expect(fetchMock).toHaveBeenCalledTimes(3)
  })

  it('gives up after the timeout', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response('', { status: 502 }))
    vi.stubGlobal('fetch', fetchMock)

    const healthy = await waitUntilHealthy('https://api.example.com/actuator/health', {
      ...fakeClock(),
      intervalMs: 1000,
      timeoutMs: 5000,
    })

    expect(healthy).toBe(false)
    expect(fetchMock.mock.calls.length).toBeGreaterThanOrEqual(5)
    expect(fetchMock.mock.calls.length).toBeLessThanOrEqual(6)
  })

  it('stops when aborted', async () => {
    const controller = new AbortController()
    controller.abort()
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)

    expect(await waitUntilHealthy('https://x/actuator/health', { signal: controller.signal })).toBe(false)
    expect(fetchMock).not.toHaveBeenCalled()
  })
})

describe('wakeService', () => {
  it('fires a no-cors request at the service health endpoint and never throws', async () => {
    const fetchMock = vi.fn().mockRejectedValue(new TypeError('network down'))
    vi.stubGlobal('fetch', fetchMock)

    wakeService('https://ai.example.com/')

    expect(fetchMock).toHaveBeenCalledWith('https://ai.example.com/health', { mode: 'no-cors', cache: 'no-store' })
  })

  it('does nothing without a URL', () => {
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)

    wakeService(undefined)

    expect(fetchMock).not.toHaveBeenCalled()
  })
})
