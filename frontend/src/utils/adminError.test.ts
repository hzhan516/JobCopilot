import { AxiosError, AxiosHeaders } from 'axios';
import { describe, expect, it } from 'vitest';

import { adminErrorMessage } from './adminError';

const t = (key: string) => key;

function httpError(status: number, data: unknown): AxiosError {
  const config = { headers: new AxiosHeaders() };
  return new AxiosError('failed', 'ERR_BAD_RESPONSE', config, {}, {
    status, statusText: '', headers: {}, config, data,
  });
}

describe('adminErrorMessage', () => {
  it('shows the server message only for a known business code', () => {
    const known = httpError(503, { message: 'AI is down', data: { errorCode: 'UNAVAILABLE' } });
    const unknown = httpError(500, { message: 'at com.internal.Host:5672', data: { errorCode: 'X' } });

    expect(adminErrorMessage(known, t, 'fallback')).toBe('AI is down');
    expect(adminErrorMessage(unknown, t, 'fallback')).toBe('fallback');
  });

  it('explains a refusal of the current user, a browser timeout and a network failure', () => {
    expect(adminErrorMessage(httpError(403, {}), t, 'fallback')).toBe('admin.common.forbidden');
    expect(adminErrorMessage(new AxiosError('t', 'ECONNABORTED'), t, 'fallback')).toBe('admin.common.timeout');
    expect(adminErrorMessage(new AxiosError('n', 'ERR_NETWORK'), t, 'fallback')).toBe('admin.common.network');
    expect(adminErrorMessage(new Error('secret'), t, 'fallback')).toBe('fallback');
  });
});
