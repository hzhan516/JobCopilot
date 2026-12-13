import { describe, expect, it, vi } from 'vitest';
import { render, waitFor } from '@testing-library/react';
import { toast } from 'sonner';

const fetchStats = vi.hoisted(() => vi.fn());

vi.mock('@/store/admin.store', () => ({
  useAdminStore: () => ({ stats: null, health: null, statsLoading: false, fetchStats }),
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

vi.mock('@/components/admin/VersionBanner', () => ({ default: () => null }));

vi.mock('sonner', () => ({ toast: { error: vi.fn() } }));

import AdminDashboard from './AdminDashboard';

describe('AdminDashboard', () => {
  it('tells the administrator when the dashboard data cannot be loaded', async () => {
    fetchStats.mockRejectedValue(new Error('boom'));

    render(<AdminDashboard />);

    await waitFor(() => {
      expect(toast.error).toHaveBeenCalledWith('admin.monitoring.loadError');
    });
  });
});
