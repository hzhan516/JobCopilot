import { fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import AdminUsers from './AdminUsers';

const updateUserStatus = vi.fn();
let status = 'ACTIVE';
let currentUserId = 'admin';

vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: currentUserId } }) }));
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));
vi.mock('@/store/admin.store', () => ({
  useAdminStore: () => ({
    users: [{ id: 'u1', email: 'a@b.test', role: 'JOB_SEEKER', status, authProvider: 'EMAIL', emailVerified: true }],
    userPage: { totalPages: 1 },
    userFilters: { page: 0, size: 20 },
    loading: false,
    fetchUsers: vi.fn(),
    setUserFilters: vi.fn(),
    updateUserRole: vi.fn(),
    updateUserStatus,
    deleteUser: vi.fn(),
  }),
}));

describe('AdminUsers account status', () => {
  beforeEach(() => updateUserStatus.mockReset());

  it('suspends an active account', () => {
    status = 'ACTIVE';
    render(<AdminUsers />);
    fireEvent.click(screen.getByRole('button', { name: 'admin.users.suspend' }));
    expect(updateUserStatus).toHaveBeenCalledWith('u1', 'SUSPENDED');
  });

  it('reactivates a suspended account', () => {
    status = 'SUSPENDED';
    render(<AdminUsers />);
    fireEvent.click(screen.getByRole('button', { name: 'admin.users.activate' }));
    expect(updateUserStatus).toHaveBeenCalledWith('u1', 'ACTIVE');
  });

  it('offers no status change for a deleted account', () => {
    status = 'DELETED';
    render(<AdminUsers />);
    expect(screen.queryByRole('button', { name: /admin\.users\.(suspend|activate)/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'admin.users.deletePermanently' })).toBeTruthy();
  });

  it('offers no actions on the signed-in administrator\'s own row', () => {
    status = 'ACTIVE';
    currentUserId = 'u1';
    render(<AdminUsers />);
    expect(screen.queryAllByRole('button', { name: /admin\.users\.|Toggle Role|Delete/ })).toHaveLength(0);
    currentUserId = 'admin';
  });
});
