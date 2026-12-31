import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import RepoCard from './RepoCard'
import type { Repository } from '../types'

const base: Repository = {
  id: 'repo-1',
  githubOwner: 'octocat',
  githubRepo: 'hello-world',
  defaultBranch: 'main',
  status: 'INDEXED',
  indexedAt: new Date().toISOString(),
  createdAt: new Date().toISOString(),
  lastIndexError: null,
  demo: false,
}

function renderCard(repo: Repository) {
  return render(
    <MemoryRouter>
      <RepoCard repo={repo} />
    </MemoryRouter>,
  )
}

describe('RepoCard', () => {
  it('shows when one of the user’s own repositories was connected', () => {
    renderCard(base)

    expect(screen.getByText(/^Connected/)).toBeInTheDocument()
    expect(screen.queryByText('Demo')).not.toBeInTheDocument()
  })

  it('marks the demo repository and the tag it was indexed at', () => {
    renderCard({ ...base, githubOwner: 'psf', githubRepo: 'requests', defaultBranch: 'v2.34.2', demo: true })

    expect(screen.getByText('Demo')).toBeInTheDocument()
    expect(screen.getByText('Open-source sample · v2.34.2')).toBeInTheDocument()
    expect(screen.getByRole('link')).toHaveAttribute('href', '/repositories/repo-1')
  })
})
