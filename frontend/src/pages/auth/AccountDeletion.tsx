import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { profileService } from '@/services/profileService';
import type { PurgeProgress } from '@/types';

const POLL_INTERVAL_MS = 5000;

/**
 * Public page for a user whose account is being removed: it can no longer sign in, so only the progress cookie
 * of this browser identifies the task.
 */
export default function AccountDeletion() {
  const { t } = useTranslation();
  // undefined: not loaded yet; null: this browser has no deletion to follow.
  const [progress, setProgress] = useState<PurgeProgress | null | undefined>(undefined);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let timer: ReturnType<typeof setTimeout>;
    let stopped = false;
    const poll = async () => {
      let done = false;
      try {
        const next = await profileService.deletionProgress();
        if (stopped) return;
        setProgress(next);
        setFailed(false);
        done = next === null || next.state === 'PURGED';
      } catch {
        if (stopped) return;
        setFailed(true);
      }
      if (!done) timer = setTimeout(poll, POLL_INTERVAL_MS);
    };
    poll();
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, []);

  return (
    <main className="mx-auto max-w-md p-6 space-y-4 text-center">
      <h1 className="text-2xl font-bold">{t('accountDeletion.title')}</h1>
      <div role="status" className="space-y-2">
        {progress === undefined && !failed && <p>{t('accountDeletion.loading')}</p>}
        {progress === null && <p>{t('accountDeletion.notFound')}</p>}
        {progress && (
          <>
            <p className="text-lg font-medium">{t(`purgeState.${progress.state}`)}</p>
            <p className="text-sm text-gray-600">
              {t(progress.state === 'PURGED' ? 'accountDeletion.done' : 'accountDeletion.pending')}
            </p>
          </>
        )}
        {failed && <p className="text-sm text-red-600">{t('accountDeletion.failed')}</p>}
      </div>
      <Link to="/login" className="inline-block text-sm underline">{t('accountDeletion.backToLogin')}</Link>
    </main>
  );
}
