import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';

const getRecentErrors = vi.hoisted(() => vi.fn());

vi.mock('@/services/adminService', () => ({ adminService: { getRecentErrors } }));
vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

import RecentErrors from './RecentErrors';

describe('RecentErrors', () => {
  beforeEach(() => vi.clearAllMocks());

  it('lists the returned errors', async () => {
    getRecentErrors.mockResolvedValue(['2026-01-01T00:00:00Z [JOB] JOB_PARSE_FAILED id=1']);

    render(<RecentErrors refreshToken={0} />);

    expect(await screen.findByText(/\[JOB\] JOB_PARSE_FAILED/)).toBeInTheDocument();
  });

  it('states that there are no errors for an empty list', async () => {
    getRecentErrors.mockResolvedValue([]);

    render(<RecentErrors refreshToken={0} />);

    expect(await screen.findByText('admin.monitoring.noErrors')).toBeInTheDocument();
  });

  it('distinguishes a failed request from an empty list', async () => {
    getRecentErrors.mockRejectedValue(new Error('500'));

    render(<RecentErrors refreshToken={0} />);

    expect(await screen.findByRole('alert')).toHaveTextContent('admin.monitoring.errorsLoadError');
    expect(screen.queryByText('admin.monitoring.noErrors')).not.toBeInTheDocument();
  });
});
