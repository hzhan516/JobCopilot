import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';

import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { adminService } from '@/services/adminService';

type State = { status: 'loading' } | { status: 'failed' } | { status: 'loaded'; errors: string[] };

export default function RecentErrors({ refreshToken }: { refreshToken: number }) {
  const { t } = useTranslation();
  const [state, setState] = useState<State>({ status: 'loading' });

  useEffect(() => {
    let active = true;
    adminService
      .getRecentErrors()
      .then((errors) => active && setState({ status: 'loaded', errors }))
      .catch(() => active && setState({ status: 'failed' }));
    return () => {
      active = false;
    };
  }, [refreshToken]);

  return (
    <Card className="mt-6">
      <CardHeader>
        <CardTitle className="text-base">{t('admin.monitoring.recentErrors')}</CardTitle>
      </CardHeader>
      <CardContent>
        {state.status === 'failed' && (
          <p role="alert" className="text-sm text-red-700">
            {t('admin.monitoring.errorsLoadError')}
          </p>
        )}
        {state.status === 'loaded' && state.errors.length === 0 && (
          <p className="text-sm text-gray-400">{t('admin.monitoring.noErrors')}</p>
        )}
        {state.status === 'loaded' && state.errors.length > 0 && (
          <ul className="space-y-1">
            {state.errors.map((error) => (
              <li key={error} className="font-mono text-xs break-all">
                {error}
              </li>
            ))}
          </ul>
        )}
      </CardContent>
    </Card>
  );
}
