import { useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import { Users, FileText, Briefcase, MessageSquare, Activity, Server } from 'lucide-react';
import { useAdminStore } from '@/store/admin.store';
import StatCard from '@/components/admin/StatCard';
import ComponentHealthGrid from '@/components/admin/ComponentHealthGrid';
import VersionBanner from '@/components/admin/VersionBanner';
import { adminErrorMessage } from '@/utils/adminError';

export default function AdminDashboard() {
  const { t } = useTranslation();
  const { stats, health, statsLoading, fetchStats } = useAdminStore();

  useEffect(() => {
    fetchStats().catch((error: unknown) => {
      toast.error(adminErrorMessage(error, t, t('admin.monitoring.loadError')));
    });
  }, [fetchStats]); // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <div>
      <h1 className="text-2xl font-bold mb-4">📊 Dashboard</h1>
      <VersionBanner />

      {statsLoading ? (
        <div className="text-gray-500">Loading...</div>
      ) : (
        <>
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4 gap-4 mb-6">
            <StatCard title="Users" value={stats?.userCount ?? '-'} icon={<Users className="w-5 h-5" />} />
            <StatCard title="Resumes" value={stats?.resumeCount ?? '-'} icon={<FileText className="w-5 h-5" />} />
            <StatCard title="Jobs" value={stats?.jobCount ?? '-'} icon={<Briefcase className="w-5 h-5" />} />
            <StatCard title="AI Calls" value={stats?.aiCallCount ?? '-'} icon={<MessageSquare className="w-5 h-5" />} />
            <StatCard title="Applications" value={stats?.applicationCount ?? '-'} icon={<Activity className="w-5 h-5" />} />
            <StatCard title="Conversations" value={stats?.conversationCount ?? '-'} icon={<Server className="w-5 h-5" />} />
          </div>

          <h2 className="text-lg font-semibold mb-3">🫀 System Health</h2>
          <ComponentHealthGrid health={health} />
        </>
      )}
    </div>
  );
}
