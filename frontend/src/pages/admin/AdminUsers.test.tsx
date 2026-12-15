import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { AxiosError, AxiosHeaders } from 'axios';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import AdminUsers from './AdminUsers';

const updateUserStatus = vi.fn();
const deleteUser = vi.fn();
const restoreUser = vi.fn();
const purgeUser = vi.fn();
const listPurges = vi.fn();
const verifyPurge = vi.fn();
const deletionAvailable = vi.fn();
let status = 'ACTIVE';
let currentUserId = 'admin';

vi.mock('@/utils/i18n', () => ({ formatDateTime: (date: string) => date }));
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
    purgeUser,
  }),
}));
vi.mock('@/services/adminService', () => ({
  adminService: { listPurges: () => listPurges(), verifyPurge: (...args: unknown[]) => verifyPurge(...args) },
}));
vi.mock('@/services/profileService', () => ({
  profileService: { deletionAvailable: () => deletionAvailable() },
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
    purgeUser.mockReset().mockResolvedValue(undefined);
    verifyPurge.mockReset().mockResolvedValue(undefined);
    listPurges.mockReset().mockResolvedValue([]);
    deletionAvailable.mockReset().mockResolvedValue(false);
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

  it('keeps permanent deletion disabled and explained while it is not enabled', async () => {
    status = 'DELETED';
    render(<AdminUsers />);
    expect(await screen.findByText('admin.users.purgeUnavailable')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /admin\.users\.(suspend|activate|delete)$/ })).toBeNull();
    expect((screen.getByRole('button', { name: 'admin.users.deletePermanently' }) as HTMLButtonElement).disabled).toBe(true);
    confirmWithPassword('admin.users.restore', 'admin.users.restoreDialog.confirm');
    expect(restoreUser).toHaveBeenCalledWith('u1', 'pw', 3);
  });

  it('purges a deleted account with the version on screen once enabled', async () => {
    status = 'DELETED';
    deletionAvailable.mockResolvedValue(true);
    render(<AdminUsers />);
    const purge = screen.getByRole('button', { name: 'admin.users.deletePermanently' }) as HTMLButtonElement;
    await waitFor(() => expect(purge.disabled).toBe(false));
    confirmWithPassword('admin.users.deletePermanently', 'admin.users.purgeDialog.confirm');
    expect(purgeUser).toHaveBeenCalledWith('u1', 'pw', 3);
  });

  it('offers no change to an account that is being purged and verifies it with evidence', async () => {
    status = 'DELETED';
    listPurges.mockResolvedValue([{
      userId: 'u1', origin: 'ADMIN', state: 'NEEDS_VERIFICATION', requestedAt: '2026-01-01T00:00:00',
      completedAt: null, pendingReason: 'UNRESOLVED_WORK', openWork: 1, unresolvedWork: 1,
    }]);
    render(<AdminUsers />);
    expect(await screen.findByText('purgeState.NEEDS_VERIFICATION')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'admin.users.restore' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'admin.purges.verify' }));
    fireEvent.change(screen.getByLabelText('admin.users.deleteDialog.passwordLabel'), { target: { value: 'pw' } });
    fireEvent.change(screen.getByLabelText('admin.purges.evidenceLabel'), { target: { value: 'relay restarted' } });
    fireEvent.click(screen.getByRole('button', { name: 'admin.purges.confirm' }));
    await waitFor(() => expect(verifyPurge).toHaveBeenCalledWith('u1', 'pw', 'relay restarted'));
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
