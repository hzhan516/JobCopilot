import { useEffect, useState } from 'react';
import { isAxiosError } from 'axios';
import { useTranslation } from 'react-i18next';
import { useAdminStore } from '@/store/admin.store';
import { useAuth } from '@/hooks/useAuth';
import { AdminDeleteUserDialog } from '@/components/admin/AdminDeleteUserDialog';
import { adminErrorMessage } from '@/utils/adminError';
import { PurgeTasks } from '@/components/admin/PurgeTasks';
import { adminService, type AdminUser } from '@/services/adminService';
import { profileService } from '@/services/profileService';
import type { PurgeTask } from '@/types';

export default function AdminUsers() {
  const { users, userPage, userFilters, loading, fetchUsers, setUserFilters, updateUserRole, updateUserStatus, deleteUser, restoreUser, purgeUser } = useAdminStore();
  const { t } = useTranslation();
  const { user: currentUser } = useAuth();
  // The version is captured when the dialog opens, so a confirmation never applies to a newer state.
  const [confirmation, setConfirmation] = useState<{ user: AdminUser; mode: 'delete' | 'restore' | 'purge' } | null>(null);
  const [pending, setPending] = useState(false);
  const [failure, setFailure] = useState('');

  const describe = (error: unknown) => adminErrorMessage(error, t, t('admin.users.changeFailed'));

  const [purgeAvailable, setPurgeAvailable] = useState(false);
  const [purges, setPurges] = useState<PurgeTask[]>([]);
  const purging = new Set(purges.map(task => task.userId));

  const loadPurges = () => {
    adminService.listPurges().then(setPurges).catch(error => setFailure(describe(error)));
  };

  useEffect(() => { fetchUsers(); }, [userFilters.page, userFilters.size]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    profileService.deletionAvailable().then(setPurgeAvailable).catch(() => setPurgeAvailable(false));
    loadPurges();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  const run = async (change: () => Promise<void>) => {
    setPending(true);
    setFailure('');
    try {
      await change();
    } catch (error) {
      setFailure(describe(error));
    } finally {
      setPending(false);
    }
  };

  const handleRoleToggle = (u: AdminUser) =>
    run(() => updateUserRole(u.id, u.role === 'ADMIN' ? 'JOB_SEEKER' : 'ADMIN', u.version));

  const handleStatusToggle = (u: AdminUser) =>
    run(() => updateUserStatus(u.id, u.status === 'ACTIVE' ? 'SUSPENDED' : 'ACTIVE', u.version));

  const openConfirmation = (user: AdminUser, mode: 'delete' | 'restore' | 'purge') => {
    setFailure('');
    setConfirmation({ user, mode });
  };

  const handleConfirm = async (password: string) => {
    if (!confirmation) return;
    const { user, mode } = confirmation;
    try {
      const change = { delete: deleteUser, restore: restoreUser, purge: purgeUser }[mode];
      await change(user.id, password, user.version);
    } catch (error) {
      // Retrying a conflict with the same version can never succeed, so the dialog closes.
      if (!isAxiosError(error) || error.response?.status !== 409) throw error;
      setFailure(describe(error));
    } finally {
      if (mode === 'purge') loadPurges();
    }
  };

  const handleVerify = async (userId: string, password: string, evidence: string) => {
    await adminService.verifyPurge(userId, password, evidence);
    loadPurges();
  };

  return (
    <div>
      <h1 className="text-2xl font-bold mb-4">👥 Users</h1>
      {failure && <p role="alert" className="mb-3 text-sm text-red-600">{failure}</p>}
      {!purgeAvailable && users.some(u => u.status === 'DELETED') && (
        <p className="mb-3 text-sm text-gray-600">{t('admin.users.purgeUnavailable')}</p>
      )}

      {loading ? (
        <div className="text-gray-500">Loading...</div>
      ) : (
        <>
          <div className="bg-white rounded-lg border overflow-hidden">
            <table className="w-full text-sm">
              <thead className="bg-gray-50 border-b">
                <tr>
                  <th className="text-left p-3 font-medium">Email</th>
                  <th className="text-left p-3 font-medium">Role</th>
                  <th className="text-left p-3 font-medium">Status</th>
                  <th className="text-left p-3 font-medium">Provider</th>
                  <th className="text-left p-3 font-medium">Verified</th>
                  <th className="text-right p-3 font-medium">Actions</th>
                </tr>
              </thead>
              <tbody>
                {users.map(u => (
                  <tr key={u.id} className="border-b last:border-none hover:bg-gray-50">
                    <td className="p-3">{u.email}</td>
                    <td className="p-3">
                      <span className={`px-2 py-0.5 rounded text-xs font-medium ${u.role === 'ADMIN' ? 'bg-purple-100 text-purple-800' : 'bg-gray-100 text-gray-800'}`}>
                        {u.role}
                      </span>
                    </td>
                    <td className="p-3">
                      <span className={`px-2 py-0.5 rounded text-xs font-medium ${u.status === 'ACTIVE' ? 'bg-green-100 text-green-800' : 'bg-red-100 text-red-800'}`}>
                        {u.status}
                      </span>
                    </td>
                    <td className="p-3 text-gray-500">{u.authProvider}</td>
                    <td className="p-3">{u.emailVerified ? '✅' : '❌'}</td>
                    <td className="p-3 text-right space-x-2">
                      {u.id !== currentUser?.userId && (
                        <>
                          {u.status !== 'DELETED' ? (
                            <>
                              <button
                                onClick={() => handleRoleToggle(u)}
                                disabled={pending}
                                className="text-xs px-2 py-1 rounded border hover:bg-gray-100 disabled:opacity-30"
                              >
                                Toggle Role
                              </button>
                              <button
                                onClick={() => handleStatusToggle(u)}
                                disabled={pending}
                                className="text-xs px-2 py-1 rounded border hover:bg-gray-100 disabled:opacity-30"
                              >
                                {t(u.status === 'ACTIVE' ? 'admin.users.suspend' : 'admin.users.activate')}
                              </button>
                              <button
                                onClick={() => openConfirmation(u, 'delete')}
                                disabled={pending}
                                className="text-xs px-2 py-1 rounded border border-red-300 text-red-600 hover:bg-red-50 disabled:opacity-30"
                              >
                                {t('admin.users.delete')}
                              </button>
                            </>
                          ) : purging.has(u.id) ? (
                            <span className="text-xs text-gray-500">{t('admin.users.purging')}</span>
                          ) : (
                            <>
                              <button
                                onClick={() => openConfirmation(u, 'restore')}
                                disabled={pending}
                                className="text-xs px-2 py-1 rounded border hover:bg-gray-100 disabled:opacity-30"
                              >
                                {t('admin.users.restore')}
                              </button>
                              <button
                                onClick={() => openConfirmation(u, 'purge')}
                                disabled={pending || !purgeAvailable}
                                title={purgeAvailable ? undefined : t('admin.users.purgeUnavailable')}
                                className="text-xs px-2 py-1 rounded border border-red-300 text-red-600 hover:bg-red-50 disabled:opacity-30"
                              >
                                {t('admin.users.deletePermanently')}
                              </button>
                            </>
                          )}
                        </>
                      )}
                    </td>
                  </tr>
                ))}
                {users.length === 0 && (
                  <tr><td colSpan={6} className="p-6 text-center text-gray-400">No users found</td></tr>
                )}
              </tbody>
            </table>
          </div>

          {/* Pagination */}
          <div className="flex items-center justify-between mt-4 text-sm text-gray-500">
            <span>{userPage.totalElements} total</span>
            <div className="space-x-2">
              <button
                disabled={userFilters.page === 0}
                onClick={() => setUserFilters({ page: userFilters.page - 1 })}
                className="px-3 py-1 rounded border disabled:opacity-30"
              >
                Prev
              </button>
              <span>Page {userFilters.page + 1} of {userPage.totalPages || 1}</span>
              <button
                disabled={userFilters.page >= userPage.totalPages - 1}
                onClick={() => setUserFilters({ page: userFilters.page + 1 })}
                className="px-3 py-1 rounded border disabled:opacity-30"
              >
                Next
              </button>
            </div>
          </div>
        </>
      )}
      <PurgeTasks tasks={purges} onRefresh={loadPurges} onVerify={handleVerify} />
      <AdminDeleteUserDialog
        open={confirmation !== null}
        email={confirmation?.user.email ?? ''}
        mode={confirmation?.mode ?? 'delete'}
        onOpenChange={(open) => { if (!open) setConfirmation(null); }}
        onConfirm={handleConfirm}
      />
    </div>
  );
}
