import { API_BASE_URL } from '../config';
import type { TokenData } from './types';

const SESSION_KEY = 'itsheaven.owner.session';
const MEMORIAL_KEY = 'itsheaven.owner.memorialId';

type ApiEnvelope<T> = { request_id: string; data: T };
type StoredSession = TokenData & { expires_at: number };
type RequestOptions = {
  method?: 'GET' | 'POST' | 'PATCH' | 'PUT' | 'DELETE';
  data?: unknown;
  auth?: boolean;
  headers?: Record<string, string>;
  retry?: boolean;
};

export class ApiError extends Error {
  constructor(public code: string, message: string, public status: number, public requestId?: string) {
    super(message);
  }
}

let refreshPromise: Promise<StoredSession> | null = null;

function clientFailure(code: string, stage: string, error: unknown): ApiError {
  const errMsg = typeof error === 'object' && error !== null && 'errMsg' in error
    ? String((error as { errMsg?: unknown }).errMsg ?? '').trim()
    : '';
  const detail = errMsg ? `（${errMsg.slice(0, 160)}）` : '';
  return new ApiError(code, `${stage}失败${detail}`, 0);
}

export function getSession(): StoredSession | null {
  return wx.getStorageSync(SESSION_KEY) || null;
}

export function isLoggedIn(): boolean {
  return Boolean(getSession()?.refresh_token);
}

export function getRememberedMemorialId(): string {
  return wx.getStorageSync(MEMORIAL_KEY) || '';
}

export function rememberMemorialId(memorialId: string): void {
  wx.setStorageSync(MEMORIAL_KEY, memorialId);
}

export function clearRememberedMemorialId(): void {
  wx.removeStorageSync(MEMORIAL_KEY);
}

export async function ensureWechatPrivacyAuthorization(): Promise<void> {
  if (typeof wx.getPrivacySetting !== 'function' || typeof wx.requirePrivacyAuthorize !== 'function') return;
  const setting = await new Promise<{ needAuthorization: boolean }>((resolve, reject) => {
    wx.getPrivacySetting({ success: resolve, fail: reject });
  });
  if (!setting.needAuthorization) return;
  await new Promise<void>((resolve, reject) => {
    wx.requirePrivacyAuthorize({ success: () => resolve(), fail: reject });
  });
}

function saveSession(data: TokenData): StoredSession {
  const session = { ...data, expires_at: Date.now() + Math.max(1, data.expires_in - 30) * 1000 };
  wx.setStorageSync(SESSION_KEY, session);
  return session;
}

export async function loginWithWechat(nickname?: string): Promise<StoredSession> {
  await ensureWechatPrivacyAuthorization();
  const loginResult = await new Promise<{ code: string }>((resolve, reject) => {
    wx.login({
      timeout: 10000,
      success: resolve,
      fail: (error: { errMsg?: string }) => reject(clientFailure('WECHAT_CLIENT_LOGIN_FAILED', '微信登录授权', error)),
    });
  });
  if (!loginResult.code) throw new ApiError('WECHAT_CODE_MISSING', '登录没有完成，请重试', 422);
  const response = await request<ApiEnvelope<TokenData>>('/api/v1/auth/wechat-miniapp/login', {
    method: 'POST', data: { code: loginResult.code, nickname: nickname?.trim() || null }, retry: false,
  });
  return saveSession(response.data);
}

export async function logout(): Promise<void> {
  try {
    if (getSession()?.access_token) await request('/api/v1/auth/logout', { method: 'POST', auth: true, retry: false });
  } finally {
    wx.removeStorageSync(SESSION_KEY);
    clearRememberedMemorialId();
  }
}

async function refreshSession(): Promise<StoredSession> {
  if (refreshPromise) return refreshPromise;
  const session = getSession();
  if (!session?.refresh_token) throw new ApiError('AUTH_REQUIRED', '登录状态已失效，请重新登录', 401);
  refreshPromise = request<ApiEnvelope<TokenData>>('/api/v1/auth/refresh', {
    method: 'POST', data: { refresh_token: session.refresh_token }, retry: false,
  }).then((response) => saveSession(response.data)).catch((error) => {
    wx.removeStorageSync(SESSION_KEY);
    throw error;
  }).finally(() => { refreshPromise = null; });
  return refreshPromise;
}

export async function ensureAccessToken(): Promise<string> {
  const session = getSession();
  if (!session) throw new ApiError('AUTH_REQUIRED', '请先使用微信登录', 401);
  if (session.expires_at > Date.now()) return session.access_token;
  return (await refreshSession()).access_token;
}

export async function request<T = unknown>(path: string, options: RequestOptions = {}): Promise<T> {
  const auth = options.auth ?? false;
  const retry = options.retry ?? true;
  const headers: Record<string, string> = { 'Content-Type': 'application/json', ...(options.headers ?? {}) };
  if (auth) headers.Authorization = `Bearer ${await ensureAccessToken()}`;

  const response = await new Promise<{ statusCode: number; data: any; header: Record<string, string> }>((resolve, reject) => {
    wx.request({
      url: `${API_BASE_URL}${path}`,
      method: options.method ?? 'GET',
      data: options.data,
      header: headers,
      success: resolve,
      fail: (error: { errMsg?: string }) => reject(clientFailure('NETWORK_REQUEST_FAILED', '连接服务', error)),
    });
  });

  if (response.statusCode === 401 && auth && retry) {
    await refreshSession();
    return request<T>(path, { ...options, retry: false });
  }
  if (response.statusCode < 200 || response.statusCode >= 300) {
    const error = response.data?.error ?? {};
    throw new ApiError(error.code ?? 'REQUEST_FAILED', error.message ?? '暂时无法完成，请稍后重试', response.statusCode, response.data?.request_id);
  }
  return response.data as T;
}

export async function putFile(uploadUrl: string, headers: Record<string, string>, filePath: string): Promise<void> {
  if (!/^https?:\/\//.test(uploadUrl)) return;
  const fileData = await new Promise<ArrayBuffer>((resolve, reject) => {
    wx.getFileSystemManager().readFile({ filePath, success: (result: any) => resolve(result.data), fail: reject });
  });
  const response = await new Promise<{ statusCode: number }>((resolve, reject) => {
    wx.request({ url: uploadUrl, method: 'PUT', data: fileData, header: headers, success: resolve, fail: reject });
  });
  if (response.statusCode < 200 || response.statusCode >= 300) {
    throw new ApiError('OBJECT_UPLOAD_FAILED', '照片或视频上传失败，请稍后重试', response.statusCode);
  }
}
