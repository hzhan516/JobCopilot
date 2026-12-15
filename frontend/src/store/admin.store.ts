import { create } from 'zustand';
import {
  adminService,
  type AdminUser,
  type SystemStats,
  type ComponentHealth,
  type AuditLog,
  type DynamicConfig,
  type QueueStats,
  type AIStatus,
  type ModelInfo,
  type ModelVersion,
  type RetrainResult,
  type PurgeResult,
  type RetryResult,
} from '@/services/adminService';

interface AdminState {
  users: AdminUser[];
  userPage: { totalElements: number; totalPages: number };
  userFilters: { page: number; size: number; role?: string; status?: string };
  stats: SystemStats | null;
  health: ComponentHealth | null;
  auditLogs: AuditLog[];
  loading: boolean;
  statsLoading: boolean;

  // Config
  configs: DynamicConfig[];
  configsLoading: boolean;

  // Monitoring / AI Service
  queueStats: QueueStats | null;
  aiStatus: AIStatus | null;
  modelInfo: ModelInfo | null;
  modelHistory: ModelVersion[];
  modelActionLoading: boolean;
  cacheFlushLoading: boolean;

  fetchUsers: () => Promise<void>;
  fetchStats: () => Promise<void>;
  fetchHealth: () => Promise<void>;
  setUserFilters: (f: Partial<AdminState['userFilters']>) => void;
  updateUserRole: (id: string, role: string, version: number) => Promise<void>;
  updateUserStatus: (id: string, status: string, version: number) => Promise<void>;
  deleteUser: (id: string, password: string, version: number) => Promise<void>;
  restoreUser: (id: string, password: string, version: number) => Promise<void>;
  purgeUser: (id: string, password: string, version: number) => Promise<void>;

  fetchConfigs: () => Promise<void>;
  updateConfig: (key: string, value: string | number | boolean) => Promise<void>;
  resetConfig: (key: string) => Promise<void>;

  fetchQueueStats: () => Promise<void>;
  fetchAIStatus: () => Promise<void>;
  fetchModelInfo: () => Promise<void>;
  fetchModelHistory: () => Promise<void>;
  triggerRetrain: () => Promise<RetrainResult>;
  rollbackModel: (version: string) => Promise<void>;
  purgeQueue: (name: string) => Promise<PurgeResult>;
  retryDlq: (name: string) => Promise<RetryResult>;
  flushAICache: () => Promise<void>;
}

export const useAdminStore = create<AdminState>((set, get) => ({
  users: [],
  userPage: { totalElements: 0, totalPages: 0 },
  userFilters: { page: 0, size: 20 },
  stats: null,
  health: null,
  auditLogs: [],
  loading: false,
  statsLoading: false,

  configs: [],
  configsLoading: false,

  queueStats: null,
  aiStatus: null,
  modelInfo: null,
  modelHistory: [],
  modelActionLoading: false,
  cacheFlushLoading: false,

  fetchUsers: async () => {
    set({ loading: true });
    try {
      const { userFilters } = get();
      const result = await adminService.listUsers(userFilters);
      set({ users: result.content, userPage: { totalElements: result.totalElements, totalPages: result.totalPages } });
    } finally {
      set({ loading: false });
    }
  },

  fetchStats: async () => {
    set({ statsLoading: true });
    try {
      const [stats, health] = await Promise.all([adminService.getStats(), adminService.getHealth()]);
      set({ stats, health });
    } catch (error) {
      // Health that could not be refreshed is unknown, not the last known value.
      set({ health: null });
      throw error;
    } finally {
      set({ statsLoading: false });
    }
  },

  fetchHealth: async () => {
    const health = await adminService.getHealth();
    set({ health });
  },

  setUserFilters: (f) => {
    set((s) => ({ userFilters: { ...s.userFilters, ...f } }));
  },

  updateUserRole: async (id, role, version) => {
    try {
      await adminService.updateUserRole(id, role, version);
    } finally {
      // Also after a failure: a conflict or a lost response leaves the list out of date.
      get().fetchUsers();
    }
  },

  updateUserStatus: async (id, status, version) => {
    try {
      await adminService.updateUserStatus(id, status, version);
    } finally {
      // Also after a failure: a conflict or a lost response leaves the list out of date.
      get().fetchUsers();
    }
  },

  deleteUser: async (id, password, version) => {
    try {
      await adminService.deleteUser(id, password, version);
    } finally {
      // Also after a failure: a conflict or a lost response leaves the list out of date.
      get().fetchUsers();
    }
  },

  restoreUser: async (id, password, version) => {
    try {
      await adminService.restoreUser(id, password, version);
    } finally {
      // Also after a failure: a conflict or a lost response leaves the list out of date.
      get().fetchUsers();
    }
  },

  purgeUser: async (id, password, version) => {
    try {
      await adminService.purgeUser(id, password, version);
    } finally {
      // Also after a failure: a conflict or a lost response leaves the list out of date.
      get().fetchUsers();
    }
  },

  fetchConfigs: async () => {
    set({ configsLoading: true });
    try {
      const configs = await adminService.getConfigs();
      set({ configs });
    } finally {
      set({ configsLoading: false });
    }
  },

  updateConfig: async (key, value) => {
    await adminService.updateConfig(key, value);
    await get().fetchConfigs();
  },

  resetConfig: async (key) => {
    await adminService.resetConfig(key);
    await get().fetchConfigs();
  },

  fetchQueueStats: async () => {
    const queueStats = await adminService.getQueueStats();
    set({ queueStats });
  },

  fetchAIStatus: async () => {
    const aiStatus = await adminService.getAIStatus();
    set({ aiStatus });
  },

  fetchModelInfo: async () => {
    const modelInfo = await adminService.getModelInfo();
    set({ modelInfo });
  },

  fetchModelHistory: async () => {
    const { versions, error } = await adminService.getModelHistory();
    if (error) throw new Error('Model history is unavailable');
    set({ modelHistory: versions });
  },

  triggerRetrain: async () => {
    set({ modelActionLoading: true });
    try {
      return await adminService.triggerRetrain();
    } finally {
      set({ modelActionLoading: false });
    }
  },

  rollbackModel: async (version) => {
    set({ modelActionLoading: true });
    try {
      await adminService.rollbackModel(version);
    } finally {
      set({ modelActionLoading: false });
    }
  },

  purgeQueue: (name) => adminService.purgeQueue(name),

  retryDlq: (name) => adminService.retryDlq(name),

  flushAICache: async () => {
    set({ cacheFlushLoading: true });
    try {
      await adminService.flushAICache();
    } finally {
      set({ cacheFlushLoading: false });
    }
  },
}));
