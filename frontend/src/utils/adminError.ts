import { isAxiosError } from 'axios';

// Only these codes carry a message written for the administrator; anything else may leak internals.
const KNOWN_CODES = new Set([
  'UNKNOWN_QUEUE', 'NOT_FOUND', 'REJECTED', 'CONFLICT',
  'SERVICE_AUTH_FAILED', 'UPSTREAM_ERROR', 'UNAVAILABLE', 'TIMEOUT',
  'REFUSED', 'FORBIDDEN', 'PURGE_UNAVAILABLE',
]);

interface ErrorBody {
  message?: string;
  data?: { errorCode?: string } | null;
}

export function adminErrorMessage(
  error: unknown,
  t: (key: string) => string,
  fallback: string,
): string {
  if (!isAxiosError<ErrorBody>(error)) return fallback;
  const body = error.response?.data;
  if (body?.message && body.data?.errorCode && KNOWN_CODES.has(body.data.errorCode)) {
    return body.message;
  }
  if (error.response?.status === 403) return t('admin.common.forbidden');
  if (error.code === 'ECONNABORTED') return t('admin.common.timeout');
  if (!error.response) return t('admin.common.network');
  return fallback;
}
