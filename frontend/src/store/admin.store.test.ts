import { beforeEach, describe, expect, it, vi } from 'vitest';

const adminServiceMock = vi.hoisted(() => ({
  getConfigs: vi.fn(),
  updateConfig: vi.fn(),
  resetConfig: vi.fn(),
  getQueueStats: vi.fn(),
  getAIStatus: vi.fn(),
  getModelInfo: vi.fn(),
  getModelHistory: vi.fn(),
  triggerRetrain: vi.fn(),
  rollbackModel: vi.fn(),
  purgeQueue: vi.fn(),
  retryDlq: vi.fn(),
  flushAICache: vi.fn(),
  listUsers: vi.fn(),
  getStats: vi.fn(),
  getHealth: vi.fn(),
}));

vi.mock('@/services/adminService', () => ({
  adminService: adminServiceMock,
}));

import { useAdminStore } from './admin.store';

const initialState = useAdminStore.getState();

describe('useAdminStore', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    useAdminStore.setState({
      ...initialState,
      configs: [],
      queueStats: null,
      aiStatus: null,
      modelInfo: null,
      modelHistory: [],
    });
  });

  it('forgets the last health result when it cannot be refreshed', async () => {
    useAdminStore.setState({
      health: { postgres: true, redis: true, rabbitmq: true, aiService: true, minio: true, minioStatus: 'ready' },
    });
    adminServiceMock.getStats.mockResolvedValue({});
    adminServiceMock.getHealth.mockRejectedValue(new Error('network'));

    await expect(useAdminStore.getState().fetchStats()).rejects.toThrow('network');

    expect(useAdminStore.getState().health).toBeNull();
  });

  it('fetches configs', async () => {
    const configs = [{ key: 'k', value: 'v', valueType: 'STRING' }];
    adminServiceMock.getConfigs.mockResolvedValueOnce(configs);

    await useAdminStore.getState().fetchConfigs();

    expect(useAdminStore.getState().configs).toEqual(configs);
    expect(useAdminStore.getState().configsLoading).toBe(false);
  });

  it('updates config and refreshes', async () => {
    adminServiceMock.updateConfig.mockResolvedValueOnce({});
    adminServiceMock.getConfigs.mockResolvedValueOnce([]);

    await useAdminStore.getState().updateConfig('k', 'v');

    expect(adminServiceMock.updateConfig).toHaveBeenCalledWith('k', 'v');
    expect(adminServiceMock.getConfigs).toHaveBeenCalled();
  });

  it('resets config and refreshes', async () => {
    adminServiceMock.resetConfig.mockResolvedValueOnce({});
    adminServiceMock.getConfigs.mockResolvedValueOnce([]);

    await useAdminStore.getState().resetConfig('k');

    expect(adminServiceMock.resetConfig).toHaveBeenCalledWith('k');
    expect(adminServiceMock.getConfigs).toHaveBeenCalled();
  });

  it('fetches queue stats', async () => {
    const stats = { queues: { q1: { depth: 1, consumers: 1 } } };
    adminServiceMock.getQueueStats.mockResolvedValueOnce(stats);

    await useAdminStore.getState().fetchQueueStats();

    expect(useAdminStore.getState().queueStats).toEqual(stats);
  });

  it('fetches AI status', async () => {
    const status = { service: 'ai', version: '1', uptime_seconds: 10, mq_connected: true };
    adminServiceMock.getAIStatus.mockResolvedValueOnce(status);

    await useAdminStore.getState().fetchAIStatus();

    expect(useAdminStore.getState().aiStatus).toEqual(status);
  });

  it('fetches model info and history', async () => {
    const info = { loaded: true, version: 'v1' };
    const history = { versions: [{ key: 'k', size: 1, last_modified: 't', version: 'v1' }] };
    adminServiceMock.getModelInfo.mockResolvedValueOnce(info);
    adminServiceMock.getModelHistory.mockResolvedValueOnce(history);

    await useAdminStore.getState().fetchModelInfo();
    await useAdminStore.getState().fetchModelHistory();

    expect(useAdminStore.getState().modelInfo).toEqual(info);
    expect(useAdminStore.getState().modelHistory).toEqual(history.versions);
  });

  it.each([
    ['triggerRetrain', () => useAdminStore.getState().triggerRetrain()],
    ['rollbackModel', () => useAdminStore.getState().rollbackModel('v1')],
    ['purgeQueue', () => useAdminStore.getState().purgeQueue('q1')],
    ['retryDlq', () => useAdminStore.getState().retryDlq('q1')],
  ] as const)('%s reports only the outcome of the operation itself', async (name, run) => {
    adminServiceMock[name].mockResolvedValueOnce({ status: 'completed' });

    await run();

    expect(adminServiceMock[name]).toHaveBeenCalled();
    expect(adminServiceMock.getModelInfo).not.toHaveBeenCalled();
    expect(adminServiceMock.getQueueStats).not.toHaveBeenCalled();
  });

  it('treats an unreadable model history as a failure, not an empty list', async () => {
    adminServiceMock.getModelHistory.mockResolvedValueOnce({ versions: [], error: 'unavailable' });

    await expect(useAdminStore.getState().fetchModelHistory()).rejects.toThrow();
  });

  it('flushes AI cache', async () => {
    adminServiceMock.flushAICache.mockResolvedValueOnce({});

    await useAdminStore.getState().flushAICache();

    expect(adminServiceMock.flushAICache).toHaveBeenCalled();
    expect(useAdminStore.getState().cacheFlushLoading).toBe(false);
  });
});
