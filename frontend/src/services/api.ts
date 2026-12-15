import axios, { type AxiosInstance, type AxiosError, type InternalAxiosRequestConfig } from 'axios';
import type { ApiResponse, AuthResponse, LoginRequest, RegisterRequest, SendVerificationCodeRequest, LoginByGoogleRequest, CaptchaChallengeResponse, CaptchaVerifyRequest } from '@/types';
import tokenStorage from './tokenStorage';
import i18n from '@/i18n';

/** 从 JWT payload 中解析角色 / Parse role from JWT payload (no verification) */
function parseJwtRole(token: string): 'ADMIN' | 'JOB_SEEKER' {
  try {
    const payload = JSON.parse(atob(token.split('.')[1]));
    return payload.role || 'JOB_SEEKER';
  } catch {
    return 'JOB_SEEKER';
  }
}


// Maximum retry attempts for transient network failures
// 网络抖动时的最大重试次数
const MAX_RETRIES = 2;

const apiClient: AxiosInstance = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || '/api',
  timeout: 30000,
  headers: {
    'Content-Type': 'application/json',
  },
});

// Attach JWT token to every outgoing request to ensure authenticated API access
// 为每个请求附加 JWT，确保后端接口的认证访问
apiClient.interceptors.request.use(
  (config: InternalAxiosRequestConfig) => {
    const token = tokenStorage.getAccessToken();
    if (token) {
      config.headers.Authorization = `Bearer ${token}`;
    }
    // 传递用户当前选择的语言，使后端 i18n 生效
    config.headers['Accept-Language'] = i18n.language || 'en';
    return config;
  },
  (error) => Promise.reject(error)
);

let isRefreshing = false;
// A null token signals refresh failure so queued callers can reject instead of hanging forever.
// token 为 null 表示刷新失败，让排队请求得以 reject，避免永久悬挂。
let refreshSubscribers: Array<(token: string | null) => void> = [];

function onRefreshed(token: string | null) {
  refreshSubscribers.forEach((cb) => cb(token));
  refreshSubscribers = [];
}

function addRefreshSubscriber(cb: (token: string | null) => void) {
  refreshSubscribers.push(cb);
}

function clearAuthAndRedirect() {
  tokenStorage.clear();
  window.location.href = '/login';
}

async function doRefreshToken(): Promise<string | null> {
  try {
    // Use a standalone axios instance to avoid interceptor recursion.
    // The refresh token is sent automatically as an HttpOnly cookie;
    // no body needed.
    // 使用独立 axios 实例避免拦截器递归；刷新令牌会通过 HttpOnly cookie 自动发送，无需请求体。
    const response = await axios.post<ApiResponse<AuthResponse>>(
      `${import.meta.env.VITE_API_BASE_URL || '/api'}/v1/auth/refresh`,
      {}
    );
    if (response.data.code === 200) {
      const { accessToken, expiresIn } = response.data.data;
      const rememberMe = tokenStorage.getRememberMe();
      tokenStorage.setTokens(accessToken, expiresIn, rememberMe);
      return accessToken;
    }
  } catch {
    // Silently fail; let the caller decide whether to redirect
    // 静默失败，由调用方决定是否跳转登录页
  }
  return null;
}

/**
 * Retryable network errors are those without a response (network layer failure),
 * excluding intentional timeouts to avoid masking slow server issues.
 *
 * 可重试错误仅限无响应的网络层失败，排除主动超时以避免掩盖服务端性能问题
 */
function isRetryableNetworkError(error: AxiosError<unknown>): boolean {
  return (
    !error.response &&
    error.code !== 'ECONNABORTED'
  );
}

// Response interceptor: handles token refresh, request retry, and unified error propagation
// 响应拦截器：统一处理 Token 续期、请求重试与错误传播
apiClient.interceptors.response.use(
  (response) => response,
  async (error: AxiosError<ApiResponse<unknown>>) => {
    const originalRequest = error.config as InternalAxiosRequestConfig & { _retry?: boolean; _retryCount?: number };

    // ===== Retry GET requests on transient network failures using exponential backoff =====
    // ===== 对 GET 请求使用指数退避重试，提高弱网环境下的请求成功率 =====
    if (
      originalRequest &&
      originalRequest.method?.toLowerCase() === 'get' &&
      isRetryableNetworkError(error)
    ) {
      const retryCount = originalRequest._retryCount ?? 0;
      if (retryCount < MAX_RETRIES) {
        originalRequest._retryCount = retryCount + 1;
        // Exponential backoff: 1s, 2s
        // 指数退避：1s, 2s
        const delayMs = 1000 * Math.pow(2, retryCount);
        await new Promise((resolve) => setTimeout(resolve, delayMs));
        return apiClient(originalRequest);
      }
    }

    // ===== Automatic token refresh on 401 =====
    // ===== Token 自动续期 =====
    if (error.response?.status === 401 && originalRequest && !originalRequest._retry) {
      // Login/register 401 should be handled by callers to show field-level errors
      // 登录/注册失败的 401 由调用方处理，以展示表单级错误提示
      if (
        originalRequest.url?.includes('/v1/auth/login/email') ||
        originalRequest.url?.includes('/v1/auth/register/email')
      ) {
        return Promise.reject(error);
      }

      // Prevent infinite loop when the refresh endpoint itself returns 401
      // 避免刷新接口返回 401 时进入死循环
      if (originalRequest.url?.includes('/v1/auth/refresh')) {
        clearAuthAndRedirect();
        return Promise.reject(error);
      }

      originalRequest._retry = true;

      if (isRefreshing) {
        // Queue subsequent requests until refresh completes
        // 刷新期间将后续请求入队，避免并发触发多次刷新
        return new Promise((resolve, reject) => {
          addRefreshSubscriber((token: string | null) => {
            if (token) {
              originalRequest.headers.Authorization = `Bearer ${token}`;
              resolve(apiClient(originalRequest));
            } else {
              // Refresh failed: reject queued callers instead of leaving them pending forever.
              // 刷新失败：reject 排队请求，避免其永久处于 pending。
              reject(error);
            }
          });
        });
      }

      isRefreshing = true;
      try {
        const newToken = await doRefreshToken();
        if (newToken) {
          onRefreshed(newToken);
          originalRequest.headers.Authorization = `Bearer ${newToken}`;
          return apiClient(originalRequest);
        }
        // Notify queued subscribers of failure so their promises reject and clear.
        // 通知排队订阅者刷新失败，使其 Promise 被 reject 并清空队列。
        onRefreshed(null);
        clearAuthAndRedirect();
      } finally {
        isRefreshing = false;
      }
    }

    return Promise.reject(error);
  }
);

export default apiClient;

export const authService = {
  getCaptchaChallenge: async (): Promise<CaptchaChallengeResponse> => {
    const response = await apiClient.get<ApiResponse<CaptchaChallengeResponse>>('/v1/auth/captcha');
    if (response.data.code === 200) {
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  verifyCaptcha: async (data: CaptchaVerifyRequest): Promise<{ captchaToken: string }> => {
    const response = await apiClient.post<ApiResponse<{ captchaToken: string }>>('/v1/auth/captcha/verify', data);
    if (response.data.code === 200) {
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  register: async (data: RegisterRequest, rememberMe = false): Promise<AuthResponse> => {
    const response = await apiClient.post<ApiResponse<AuthResponse>>('/v1/auth/register/email', data);
    if (response.data.code === 200) {
      const { accessToken, expiresIn, ...user } = response.data.data;
      tokenStorage.setTokens(accessToken, expiresIn, rememberMe);
      tokenStorage.setUser({ userId: user.userId, email: user.email, role: parseJwtRole(accessToken) }, rememberMe);
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  sendVerificationCode: async (data: SendVerificationCodeRequest): Promise<void> => {
    const response = await apiClient.post<ApiResponse<null>>('/v1/auth/send-verification-code', data);
    if (response.data.code !== 200) {
      throw new Error(response.data.message);
    }
  },

  isEmailVerificationEnabled: async (): Promise<boolean> => {
    const response = await apiClient.get<ApiResponse<boolean>>('/v1/auth/email-verification-enabled');
    return response.data.code === 200 ? response.data.data : false;
  },

  login: async (data: LoginRequest, rememberMe = false): Promise<AuthResponse> => {
    const response = await apiClient.post<ApiResponse<AuthResponse>>('/v1/auth/login/email', data);
    if (response.data.code === 200) {
      const { accessToken, expiresIn, ...user } = response.data.data;
      tokenStorage.setTokens(accessToken, expiresIn, rememberMe);
      tokenStorage.setUser({ userId: user.userId, email: user.email, role: parseJwtRole(accessToken) }, rememberMe);
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  /** Admin portal login: email and password only. */
  loginAdmin: async (data: LoginRequest, rememberMe = false): Promise<AuthResponse> => {
    const response = await apiClient.post<ApiResponse<AuthResponse>>('/v1/auth/login/admin', data);
    if (response.data.code === 200) {
      const { accessToken, expiresIn, ...user } = response.data.data;
      tokenStorage.setTokens(accessToken, expiresIn, rememberMe);
      tokenStorage.setUser({ userId: user.userId, email: user.email, role: parseJwtRole(accessToken) }, rememberMe);
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  loginByGoogle: async (data: LoginByGoogleRequest, rememberMe = false): Promise<AuthResponse> => {
    const response = await apiClient.post<ApiResponse<AuthResponse>>('/v1/auth/login/google', data);
    if (response.data.code === 200) {
      const { accessToken, expiresIn, ...user } = response.data.data;
      tokenStorage.setTokens(accessToken, expiresIn, rememberMe);
      tokenStorage.setUser({ userId: user.userId, email: user.email, role: parseJwtRole(accessToken) }, rememberMe);
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  logout: async () => {
    try {
      // Notify backend to invalidate the refresh token / 通知后端使 refresh token 失效
      await apiClient.post('/v1/auth/logout');
    } catch {
      // Ignore backend errors during logout — local cleanup is the critical path
      // 忽略后端错误 — 本地清理是关键路径
    }
    tokenStorage.clear();
  },

  getCurrentUser: (): { userId: string; email: string; role: 'ADMIN' | 'JOB_SEEKER' } | null => {
    return tokenStorage.getUser();
  },

  isAuthenticated: (): boolean => {
    return !!tokenStorage.getAccessToken();
  },

  isTokenExpired: (): boolean => {
    return tokenStorage.isTokenExpired();
  },
};
