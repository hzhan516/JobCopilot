import { AlertCircle, CheckCircle2, HelpCircle } from 'lucide-react';
import { useTranslation } from 'react-i18next';

import type { ComponentHealth } from '@/services/adminService';

type Tone = 'ok' | 'down' | 'unknown';

const TONES: Record<Tone, { className: string; Icon: typeof CheckCircle2 }> = {
  ok: { className: 'bg-green-50 border-green-200 text-green-800', Icon: CheckCircle2 },
  down: { className: 'bg-red-50 border-red-200 text-red-800', Icon: AlertCircle },
  unknown: { className: 'bg-amber-50 border-amber-200 text-amber-800', Icon: HelpCircle },
};

const MINIO_TONES: Record<ComponentHealth['minioStatus'], Tone> = {
  ready: 'ok',
  unavailable: 'down',
  unknown: 'unknown',
};


export default function ComponentHealthGrid({ health }: { health: ComponentHealth | null }) {
  const { t } = useTranslation();
  const minioStatus = health?.minioStatus ?? 'unknown';
  // Without health data nothing is known to be down.
  const toTone = (ok: boolean | undefined): Tone => (health ? (ok ? 'ok' : 'down') : 'unknown');
  const unknownDetail = health ? undefined : t('admin.monitoring.minioStatus.unknown');
  const items: { label: string; tone: Tone; detail?: string }[] = [
    { label: 'PostgreSQL', tone: toTone(health?.postgres), detail: unknownDetail },
    { label: 'Redis', tone: toTone(health?.redis), detail: unknownDetail },
    { label: 'RabbitMQ', tone: toTone(health?.rabbitmq), detail: unknownDetail },
    { label: 'AI Service', tone: toTone(health?.aiService), detail: unknownDetail },
    {
      label: 'MinIO',
      tone: MINIO_TONES[minioStatus],
      detail: t(`admin.monitoring.minioStatus.${minioStatus}`),
    },
  ];

  return (
    <ul className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-5 gap-3">
      {items.map(({ label, tone, detail }) => {
        const { className, Icon } = TONES[tone];
        return (
          <li key={label} className={`flex items-center gap-2 rounded-lg border px-4 py-3 ${className}`}>
            <Icon className="w-5 h-5" />
            <span className="text-sm font-medium">{label}</span>
            {detail && <span className="text-xs">{detail}</span>}
          </li>
        );
      })}
    </ul>
  );
}
