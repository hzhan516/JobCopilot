import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';

const mockStore = vi.hoisted(() => ({
  stats: null,
  health: null,
  queueStats: null,
  statsLoading: false,
  fetchStats: vi.fn(),
  fetchQueueStats: vi.fn(),
  purgeQueue: vi.fn(),
  retryDlq: vi.fn(),
}));

vi.mock('@/store/admin.store', () => ({
  useAdminStore: (selector?: (state: typeof mockStore) => unknown) =>
    selector ? selector(mockStore) : mockStore,
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
  }),
}));

vi.mock('@/services/adminService', () => ({
  adminService: { getRecentErrors: vi.fn().mockResolvedValue([]) },
}));

vi.mock('sonner', () => ({
  toast: {
    success: vi.fn(),
    error: vi.fn(),
    warning: vi.fn(),
  },
}));

import AdminMonitoring from './AdminMonitoring';

describe('AdminMonitoring', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockStore.fetchStats.mockResolvedValue(undefined);
    mockStore.fetchQueueStats.mockResolvedValue(undefined);
    mockStore.purgeQueue.mockResolvedValue(undefined);
    mockStore.stats = null;
    mockStore.health = null;
    mockStore.queueStats = null;
    mockStore.statsLoading = false;
  });

  it('renders title and refreshes on mount', async () => {
    render(<AdminMonitoring />);

    expect(screen.getByText('admin.monitoring.title')).toBeInTheDocument();
    await waitFor(() => {
      expect(mockStore.fetchStats).toHaveBeenCalled();
      expect(mockStore.fetchQueueStats).toHaveBeenCalled();
    });
  });

  it('renders health status grid', async () => {
    mockStore.health = {
      postgres: true,
      redis: false,
      rabbitmq: true,
      aiService: true,
      minio: false,
    };

    render(<AdminMonitoring />);

    await waitFor(() => {
      expect(screen.getByText('PostgreSQL')).toBeInTheDocument();
      expect(screen.getByText('Redis')).toBeInTheDocument();
    });
  });

  it('renders queue table with actions', async () => {
    mockStore.queueStats = {
      queues: {
        'ai.queue.job.parse': { depth: 3, consumers: 1 },
        'ai.queue.feedback': { depth: 0, consumers: 1 },
      },
    };

    render(<AdminMonitoring />);

    await waitFor(() => {
      expect(screen.getByText('ai.queue.job.parse')).toBeInTheDocument();
      expect(screen.getByText('3')).toBeInTheDocument();
      expect(screen.getAllByText('admin.monitoring.purge').length).toBe(2);
    });
  });

  it('opens confirm dialog when purge is clicked', async () => {
    mockStore.queueStats = {
      queues: {
        'ai.queue.job.parse': { depth: 1, consumers: 1 },
      },
    };

    render(<AdminMonitoring />);

    await waitFor(() => screen.getByText('ai.queue.job.parse'));
    fireEvent.click(screen.getByText('admin.monitoring.purge'));

    await waitFor(() => {
      expect(screen.getAllByText('common.confirm').length).toBeGreaterThanOrEqual(1);
    });
  });

  it('labels each statistic with what it counts', async () => {
    mockStore.stats = {
      userCount: 11, resumeCount: 22, jobCount: 33,
      conversationCount: 44, applicationCount: 55, aiCallCount: 66,
    } as never;

    render(<AdminMonitoring />);

    for (const [label, value] of [['users', '11'], ['resumes', '22'], ['jobs', '33'],
      ['conversations', '44'], ['applications', '55'], ['aiCalls', '66']]) {
      const card = screen.getByText(`admin.stats.${label}`).closest('[data-testid="stat-card"]');
      expect(card).toHaveTextContent(value);
    }
  });

  it('does not present a failed queue request as an empty queue list, and recovers', async () => {
    mockStore.fetchQueueStats.mockRejectedValueOnce(new Error('boom'));

    render(<AdminMonitoring />);

    expect(await screen.findByRole('alert')).toHaveTextContent('admin.monitoring.queueLoadError');
    expect(screen.queryByText('admin.monitoring.noQueues')).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('admin.monitoring.refresh'));

    await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument());
  });

  it('shows unreachable queues as unavailable instead of zero consumers', async () => {
    mockStore.queueStats = {
      queues: { 'ai.queue.feedback': { depth: 'connection_error', consumers: 0 } },
    } as never;

    render(<AdminMonitoring />);

    expect(await screen.findByRole('alert')).toHaveTextContent('admin.monitoring.queuePartial');
    expect(screen.getByText('admin.monitoring.queueUnavailable')).toBeInTheDocument();
    expect(screen.queryByText('0')).not.toBeInTheDocument();
    expect(screen.queryByText('connection_error')).not.toBeInTheDocument();
  });

  it('reports a successful purge even when the following refresh fails', async () => {
    const { toast } = await import('sonner');
    mockStore.queueStats = { queues: { 'ai.queue.feedback': { depth: 1, consumers: 1 } } } as never;
    mockStore.fetchQueueStats.mockResolvedValueOnce(undefined).mockRejectedValue(new Error('boom'));

    render(<AdminMonitoring />);
    fireEvent.click(await screen.findByText('admin.monitoring.purge'));
    fireEvent.click(screen.getByRole('button', { name: 'common.confirm' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('admin.monitoring.queueLoadError');
    expect(toast.success).toHaveBeenCalledWith('admin.monitoring.purgeSuccess');
    expect(toast.error).not.toHaveBeenCalledWith('admin.monitoring.purgeError');
  });

  it.each([
    [{ messages_retried: 2, skipped: 1, failed: 0, remaining: 0 }, 'success'],
    [{ messages_retried: 0, skipped: 0, failed: 1, remaining: 0 }, 'warning'],
    [{ messages_retried: 1, skipped: 0, failed: 0, remaining: 5 }, 'warning'],
  ] as const)('reports the dead-letter counts %o as %s', async (counts, level) => {
    const { toast } = await import('sonner');
    mockStore.queueStats = { queues: { 'ai.queue.feedback': { depth: 1, consumers: 1 } } } as never;
    mockStore.retryDlq.mockResolvedValueOnce({ queue: 'ai.queue.feedback', ...counts });

    render(<AdminMonitoring />);
    fireEvent.click(await screen.findByText('admin.monitoring.retryDlq'));
    fireEvent.click(screen.getByRole('button', { name: 'common.confirm' }));

    await waitFor(() => expect(toast[level]).toHaveBeenCalledWith('admin.monitoring.retryDlqResult'));
  });

  it('offers retry but not purge on a result queue', async () => {
    mockStore.queueStats = {
      queues: { 'backend.queue.conversation': { depth: 0, consumers: 1, purgeable: false } },
    } as never;

    render(<AdminMonitoring />);

    expect(await screen.findByText('admin.monitoring.retryDlq')).toBeInTheDocument();
    expect(screen.queryByText('admin.monitoring.purge')).not.toBeInTheDocument();
  });
});
