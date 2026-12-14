import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { AxiosError, AxiosHeaders } from 'axios';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import AdminUsers from './AdminUsers';

const updateUserStatus = vi.fn();
const deleteUser = vi.fn();
const restoreUser = vi.fn();
let status = 'ACTIVE';
let currentUserId = 'admin';

vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: currentUserId } }) }));
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));
vi.mock('@/store/admin.store', () => ({
  useAdminStore: () => ({
    users: [{ id: 'u1', email: 'a@b.test', role: 'JOB_SEEKER', status, authProvider: 'EMAIL', emailVerified: true, version: 3 }],
    userPage: { totalPages: 1 },
    userFilters: { page: 0, size: 20 },
    loading: false,
    fetchUsers: vi.fn(),
    setUserFilters: vi.fn(),
    updateUserRole: vi.fn(),
    updateUserStatus,
    deleteUser,
    restoreUser,
  }),
}));

function conflict(message: string) {
  const config = { headers: new AxiosHeaders() };
  return new AxiosError('conflict', 'ERR_BAD_REQUEST', config, {}, {
    status: 409, statusText: 'Conflict', headers: {}, config, data: { message, data: { errorCode: 'CONFLICT' } },
  });
}

function confirmWithPassword(opener: string, confirm: string) {
  fireEvent.click(screen.getByRole('button', { name: opener }));
  fireEvent.change(screen.getByLabelText('admin.users.deleteDialog.passwordLabel'), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: confirm }));
}

describe('AdminUsers', () => {
  beforeEach(() => {
    status = 'ACTIVE';
    currentUserId = 'admin';
    updateUserStatus.mockReset().mockResolvedValue(undefined);
    deleteUser.mockReset().mockResolvedValue(undefined);
    restoreUser.mockReset().mockResolvedValue(undefined);
  });

  it('suspends an active account with the version on screen', () => {
    render(<AdminUsers />);
    fireEvent.click(screen.getByRole('button', { name: 'admin.users.suspend' }));
    expect(updateUserStatus).toHaveBeenCalledWith('u1', 'SUSPENDED', 3);
  });

  it('reactivates a suspended account', () => {
    status = 'SUSPENDED';
    render(<AdminUsers />);
    fireEvent.click(screen.getByRole('button', { name: 'admin.users.activate' }));
    expect(updateUserStatus).toHaveBeenCalledWith('u1', 'ACTIVE', 3);
  });

  it('ignores further clicks while a change is pending', () => {
    updateUserStatus.mockReturnValue(new Promise(() => {}));
    render(<AdminUsers />);
    const suspend = screen.getByRole('button', { name: 'admin.users.suspend' });
    fireEvent.click(suspend);
    fireEvent.click(suspend);
    expect(updateUserStatus).toHaveBeenCalledTimes(1);
  });

  it('shows why a change was refused', async () => {
    updateUserStatus.mockRejectedValue(conflict('changed elsewhere'));
    render(<AdminUsers />);
    fireEvent.click(screen.getByRole('button', { name: 'admin.users.suspend' }));
    expect((await screen.findByRole('alert')).textContent).toBe('changed elsewhere');
  });

  it('offers only restore for a deleted account, with permanent deletion disabled and explained', () => {
    status = 'DELETED';
    render(<AdminUsers />);
    expect(screen.queryByRole('button', { name: /admin\.users\.(suspend|activate|delete)$/ })).toBeNull();
    expect((screen.getByRole('button', { name: 'admin.users.deletePermanently' }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText('admin.users.purgeUnavailable')).toBeTruthy();
    confirmWithPassword('admin.users.restore', 'admin.users.restoreDialog.confirm');
    expect(restoreUser).toHaveBeenCalledWith('u1', 'pw', 3);
  });

  it('soft deletes with the version on screen', () => {
    render(<AdminUsers />);
    confirmWithPassword('admin.users.delete', 'admin.users.deleteDialog.confirm');
    expect(deleteUser).toHaveBeenCalledWith('u1', 'pw', 3);
  });

  it('closes a stale confirmation and reports the conflict on the page', async () => {
    deleteUser.mockRejectedValue(conflict('changed elsewhere'));
    render(<AdminUsers />);
    confirmWithPassword('admin.users.delete', 'admin.users.deleteDialog.confirm');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByRole('alert').textContent).toBe('changed elsewhere');
  });

  it('offers no actions on the signed-in administrator\'s own row', () => {
    currentUserId = 'u1';
    render(<AdminUsers />);
    expect(screen.queryAllByRole('button', { name: /admin\.users\.|Toggle Role|Delete/ })).toHaveLength(0);
  });
});
