import { useEffect, useState } from 'react';
import {
  Activity,
  FileText,
  Briefcase,
  MessageSquare,
  Server,
  Users,
  RefreshCw,
  Trash2,
  RotateCcw,
  Loader2,
} from 'lucide-react';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';

import { useAdminStore } from '@/store/admin.store';
import { adminErrorMessage } from '@/utils/adminError';
import StatCard from '@/components/admin/StatCard';
import ComponentHealthGrid from '@/components/admin/ComponentHealthGrid';
import RecentErrors from '@/components/admin/RecentErrors';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';

const AUTO_REFRESH_INTERVAL_MS = 30_000;

export default function AdminMonitoring() {
  const { t } = useTranslation();
  const [autoRefresh, setAutoRefresh] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [refreshToken, setRefreshToken] = useState(0);
  const [queueError, setQueueError] = useState<string | null>(null);
  const [confirmAction, setConfirmAction] = useState<
    { type: 'purge' | 'retry'; queue: string } | null
  >(null);

  const {
    stats,
    health,
    statsLoading,
    queueStats,
    fetchStats,
    fetchQueueStats,
    purgeQueue,
    retryDlq,
  } = useAdminStore();

  const loadQueues = async () => {
    try {
      await fetchQueueStats();
      setQueueError(null);
    } catch (error) {
      setQueueError(adminErrorMessage(error, t, t('admin.monitoring.queueLoadError')));
    }
  };

  const loadStats = async () => {
    try {
      await fetchStats();
    } catch (error) {
      toast.error(adminErrorMessage(error, t, t('admin.monitoring.loadError')));
    }
  };

  const refresh = async () => {
    setRefreshing(true);
    setRefreshToken((token) => token + 1);
    await Promise.all([loadStats(), loadQueues()]);
    setRefreshing(false);
  };

  useEffect(() => {
    const init = async () => {
      setRefreshing(true);
      await Promise.all([loadStats(), loadQueues()]);
      setRefreshing(false);
    };
    init();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!autoRefresh) return undefined;
    const id = setInterval(refresh, AUTO_REFRESH_INTERVAL_MS);
    return () => clearInterval(id);
  }, [autoRefresh]); // eslint-disable-line react-hooks/exhaustive-deps

  const handleConfirm = async () => {
    if (!confirmAction) return;
    const { type, queue } = confirmAction;
    try {
      if (type === 'purge') {
        await purgeQueue(queue);
        toast.success(t('admin.monitoring.purgeSuccess'));
      } else {
        const result = await retryDlq(queue);
        const summary = t('admin.monitoring.retryDlqResult', {
          requeued: result.messages_retried,
          skipped: result.skipped,
          failed: result.failed,
          remaining: result.remaining,
        });
        const incomplete = result.failed > 0 || result.remaining > 0;
        toast[incomplete ? 'warning' : 'success'](summary);
      }
    } catch (error) {
      const fallback = type === 'purge' ? t('admin.monitoring.purgeError') : t('admin.monitoring.retryDlqError');
      toast.error(adminErrorMessage(error, t, fallback));
      return;
    } finally {
      setConfirmAction(null);
    }
    // Separate from the operation: a failed refresh must not report the operation as failed.
    await loadQueues();
  };

  const queues = queueStats ? Object.entries(queueStats.queues) : [];
  const unavailable = queues.filter(([, stat]) => typeof stat.depth !== 'number').length;

  return (
    <div>
      <div className="flex items-center justify-between mb-4">
        <h1 className="text-2xl font-bold">{t('admin.monitoring.title')}</h1>
        <div className="flex items-center gap-3">
          <label className="flex items-center gap-2 text-sm text-gray-600 cursor-pointer">
            <Checkbox
              checked={autoRefresh}
              onCheckedChange={(checked) => setAutoRefresh(checked === true)}
            />
            {t('admin.monitoring.autoRefresh')}
          </label>
          <Button
            variant="outline"
            size="sm"
            onClick={refresh}
            disabled={refreshing || statsLoading}
          >
            {refreshing || statsLoading ? (
              <Loader2 className="w-4 h-4 animate-spin" />
            ) : (
              <RefreshCw className="w-4 h-4" />
            )}
            {t('admin.monitoring.refresh')}
          </Button>
        </div>
      </div>

      <Card className="mb-6">
        <CardHeader>
          <CardTitle className="text-base">{t('admin.monitoring.componentHealth')}</CardTitle>
        </CardHeader>
        <CardContent>
          <ComponentHealthGrid health={health} />
        </CardContent>
      </Card>

      <Card className="mb-6">
        <CardHeader>
          <CardTitle className="text-base">{t('admin.monitoring.systemStats')}</CardTitle>
        </CardHeader>
        <CardContent>
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-6 gap-4">
            <StatCard
              title={t('admin.stats.resumes')}
              value={stats?.resumeCount ?? '-'}
              icon={<FileText className="w-5 h-5" />}
            />
            <StatCard
              title={t('admin.stats.jobs')}
              value={stats?.jobCount ?? '-'}
              icon={<Briefcase className="w-5 h-5" />}
            />
            <StatCard
              title={t('admin.stats.conversations')}
              value={stats?.conversationCount ?? '-'}
              icon={<MessageSquare className="w-5 h-5" />}
            />
            <StatCard
              title={t('admin.stats.applications')}
              value={stats?.applicationCount ?? '-'}
              icon={<Activity className="w-5 h-5" />}
            />
            <StatCard
              title={t('admin.stats.aiCalls')}
              value={stats?.aiCallCount ?? '-'}
              icon={<Server className="w-5 h-5" />}
            />
            <StatCard
              title={t('admin.stats.users')}
              value={stats?.userCount ?? '-'}
              icon={<Users className="w-5 h-5" />}
            />
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle className="text-base">{t('admin.monitoring.queueStatus')}</CardTitle>
        </CardHeader>
        <CardContent>
          {queueError && (
            <p role="alert" className="mb-3 text-sm text-red-700">
              {queueError}
              {queues.length > 0 && ` ${t('admin.monitoring.staleData')}`}
            </p>
          )}
          {!queueError && unavailable > 0 && (
            <p role="alert" className="mb-3 text-sm text-amber-700">
              {t('admin.monitoring.queuePartial')}
            </p>
          )}
          <div className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-gray-50 border-b">
                <tr>
                  <th className="text-left p-3 font-medium">{t('admin.monitoring.queueName')}</th>
                  <th className="text-left p-3 font-medium">{t('admin.monitoring.depth')}</th>
                  <th className="text-left p-3 font-medium">{t('admin.monitoring.consumers')}</th>
                  <th className="text-right p-3 font-medium">{t('admin.monitoring.actions')}</th>
                </tr>
              </thead>
              <tbody>
                {queues.length === 0 && !queueError && (
                  <tr>
                    <td colSpan={4} className="p-6 text-center text-gray-400">
                      {queueStats ? t('admin.monitoring.noQueues') : t('common.loading')}
                    </td>
                  </tr>
                )}
                {queues.map(([name, stat]) => (
                  <tr key={name} className="border-b last:border-none hover:bg-gray-50">
                    <td className="p-3 font-mono text-xs">{name}</td>
                    <td className="p-3">
                      {typeof stat.depth === 'number' ? stat.depth : t('admin.monitoring.queueUnavailable')}
                    </td>
                    <td className="p-3">{typeof stat.depth === 'number' ? stat.consumers : '-'}</td>
                    <td className="p-3 text-right space-x-2">
                      {stat.purgeable !== false && (
                        <Button
                          variant="outline"
                          size="sm"
                          onClick={() => setConfirmAction({ type: 'purge', queue: name })}
                        >
                          <Trash2 className="w-3.5 h-3.5 mr-1" />
                          {t('admin.monitoring.purge')}
                        </Button>
                      )}
                      <Button
                        variant="outline"
                        size="sm"
                        onClick={() => setConfirmAction({ type: 'retry', queue: name })}
                      >
                        <RotateCcw className="w-3.5 h-3.5 mr-1" />
                        {t('admin.monitoring.retryDlq')}
                      </Button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </CardContent>
      </Card>

      <RecentErrors refreshToken={refreshToken} />

      <Dialog open={!!confirmAction} onOpenChange={(open) => !open && setConfirmAction(null)}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t('common.confirm')}</DialogTitle>
            <DialogDescription>
              {confirmAction?.type === 'purge'
                ? t('admin.monitoring.purgeConfirm', { queue: confirmAction.queue })
                : t('admin.monitoring.retryDlqConfirm', { queue: confirmAction?.queue ?? '' })}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" onClick={() => setConfirmAction(null)}>
              {t('common.cancel')}
            </Button>
            <Button
              variant={confirmAction?.type === 'purge' ? 'destructive' : 'default'}
              onClick={handleConfirm}
            >
              {t('common.confirm')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
}
