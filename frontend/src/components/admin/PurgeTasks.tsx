import { useState, type FormEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog';
import { adminErrorMessage } from '@/utils/adminError';
import { formatDateTime } from '@/utils/i18n';
import type { PurgeTask } from '@/types';

const MAX_EVIDENCE_LENGTH = 500;

interface PurgeTasksProps {
  tasks: PurgeTask[];
  onRefresh: () => void;
  onVerify: (userId: string, password: string, evidence: string) => Promise<void>;
}

/** Purges in progress and finished, with the evidence dialog for those that cannot continue by themselves. */
export function PurgeTasks({ tasks, onRefresh, onVerify }: PurgeTasksProps) {
  const { t } = useTranslation();
  const [selected, setSelected] = useState<string | null>(null);
  const [password, setPassword] = useState('');
  const [evidence, setEvidence] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState('');

  const close = () => {
    setSelected(null);
    setPassword('');
    setEvidence('');
    setFailure('');
  };

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (!selected || !password || !evidence.trim() || busy) return;
    setBusy(true);
    setFailure('');
    try {
      await onVerify(selected, password, evidence.trim());
      close();
    } catch (error) {
      setFailure(adminErrorMessage(error, t, t('admin.users.changeFailed')));
    } finally {
      setBusy(false);
    }
  };

  if (tasks.length === 0) return null;

  return (
    <section className="mt-6">
      <div className="mb-2 flex items-center justify-between">
        <h2 className="text-lg font-semibold">{t('admin.purges.title')}</h2>
        <button onClick={onRefresh} className="text-xs px-2 py-1 rounded border hover:bg-gray-100">
          {t('admin.purges.refresh')}
        </button>
      </div>
      <ul className="bg-white rounded-lg border divide-y text-sm">
        {tasks.map(task => (
          <li key={task.userId} className="flex flex-wrap items-center gap-3 p-3">
            <span className="font-mono text-xs">{task.userId}</span>
            <span className="font-medium">{t(`purgeState.${task.state}`)}</span>
            <span className="text-gray-500">{formatDateTime(task.requestedAt)}</span>
            {task.pendingReason && <span className="text-gray-500">{t(`purgeReason.${task.pendingReason}`)}</span>}
            {task.openWork > 0 && (
              <span className="text-gray-500">
                {t('admin.purges.work', { open: task.openWork, unresolved: task.unresolvedWork })}
              </span>
            )}
            {task.state === 'NEEDS_VERIFICATION' && (
              <button onClick={() => setSelected(task.userId)} className="ml-auto text-xs px-2 py-1 rounded border">
                {t('admin.purges.verify')}
              </button>
            )}
          </li>
        ))}
      </ul>
      <Dialog open={selected !== null} onOpenChange={(open) => { if (!open) close(); }}>
        <DialogContent>
          <form onSubmit={submit} className="space-y-4">
            <DialogHeader>
              <DialogTitle>{t('admin.purges.verify')}</DialogTitle>
              <DialogDescription>{t('admin.purges.verifyWarning')}</DialogDescription>
            </DialogHeader>
            <Input
              value={evidence}
              onChange={(event) => setEvidence(event.target.value)}
              maxLength={MAX_EVIDENCE_LENGTH}
              placeholder={t('admin.purges.evidenceLabel')}
              aria-label={t('admin.purges.evidenceLabel')}
            />
            <Input
              type="password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              autoComplete="current-password"
              placeholder={t('admin.users.deleteDialog.passwordLabel')}
              aria-label={t('admin.users.deleteDialog.passwordLabel')}
            />
            {failure && <p role="alert" className="text-sm text-red-600">{failure}</p>}
            <DialogFooter>
              <Button type="button" variant="outline" onClick={close}>{t('common.cancel')}</Button>
              <Button type="submit" variant="destructive" disabled={!password || !evidence.trim() || busy}>
                {t('admin.purges.confirm')}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </section>
  );
}
