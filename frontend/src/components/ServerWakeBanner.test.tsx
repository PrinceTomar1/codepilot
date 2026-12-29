import { act, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ServerWakeBanner, { SLOW_AFTER_MS } from './ServerWakeBanner'

describe('ServerWakeBanner', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.unstubAllEnvs()
  })

  it('shows nothing when the backend answers straight away', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{"status":"UP"}', { status: 200 })))

    render(<ServerWakeBanner />)
    await act(async () => {
      await vi.advanceTimersByTimeAsync(SLOW_AFTER_MS + 100)
    })

    expect(screen.queryByRole('status')).not.toBeInTheDocument()
  })

  it('explains the delay while a sleeping backend starts, then disappears', async () => {
    let wakeUp!: (r: Response) => void
    vi.stubGlobal('fetch', vi.fn(() => new Promise<Response>((resolve) => (wakeUp = resolve))))

    render(<ServerWakeBanner />)
    await act(async () => {
      await vi.advanceTimersByTimeAsync(SLOW_AFTER_MS + 100)
    })
    expect(screen.getByRole('status')).toHaveTextContent('Starting the server')

    await act(async () => {
      wakeUp(new Response('{"status":"UP"}', { status: 200 }))
      await vi.advanceTimersByTimeAsync(0)
    })
    expect(screen.queryByRole('status')).not.toBeInTheDocument()
  })

  it('wakes the AI service in parallel when its URL is configured', async () => {
    vi.stubEnv('VITE_AI_SERVICE_URL', 'https://ai.example.com')
    const fetchMock = vi.fn().mockResolvedValue(new Response('', { status: 200 }))
    vi.stubGlobal('fetch', fetchMock)

    render(<ServerWakeBanner />)
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0)
    })

    expect(fetchMock).toHaveBeenCalledWith('https://ai.example.com/health', { mode: 'no-cors', cache: 'no-store' })
    expect(fetchMock.mock.calls.some(([url]) => String(url).endsWith('/actuator/health'))).toBe(true)
  })
})
