import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { apiClient } from '../api/client'
import { AuthProvider } from '../context/AuthContext'
import Layout from './Layout'

function renderLayout() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <AuthProvider>
          <Layout>page content</Layout>
        </AuthProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

/** The phone menu: closed by default, and every way out of it works. */
describe('Layout menu', () => {
  beforeEach(() => {
    vi.spyOn(apiClient, 'get').mockResolvedValue({ data: [] })
  })

  it('opens from the menu button and closes from the backdrop', async () => {
    renderLayout()
    const open = screen.getByRole('button', { name: 'Open menu' })
    expect(open).toHaveAttribute('aria-expanded', 'false')

    await userEvent.click(open)
    expect(open).toHaveAttribute('aria-expanded', 'true')

    await userEvent.click(screen.getByRole('button', { name: 'Close menu' }))
    expect(open).toHaveAttribute('aria-expanded', 'false')
    expect(screen.queryByRole('button', { name: 'Close menu' })).not.toBeInTheDocument()
  })

  it('closes when a link is followed, and with Escape', async () => {
    renderLayout()
    const open = screen.getByRole('button', { name: 'Open menu' })

    await userEvent.click(open)
    await userEvent.click(screen.getByRole('link', { name: 'Dashboard' }))
    expect(open).toHaveAttribute('aria-expanded', 'false')

    await userEvent.click(open)
    await userEvent.keyboard('{Escape}')
    expect(open).toHaveAttribute('aria-expanded', 'false')
  })
})
