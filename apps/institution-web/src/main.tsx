import { StrictMode, useMemo, useState } from 'react';
import { createRoot } from 'react-dom/client';
import './style.css';

const API_BASE = import.meta.env.VITE_API_BASE_URL ?? '';
const TOKEN_KEY = 'itsheaven.institution.accessToken';
const REFRESH_KEY = 'itsheaven.institution.refreshToken';
const ORG_KEY = 'itsheaven.institution.organizationId';

type TokenResponse = { data: { access_token: string; refresh_token: string } };
type ApiErrorBody = { error?: { code?: string; message?: string } };
type StaffView = {
  id: string; organization_id: string; store_id?: string | null; username: string; display_name: string;
  roles: string[]; require_totp: boolean; totp_confirmed_at?: string | null; status: string;
  created_at: string; version: number;
};
type TotpSetup = { staff_id?: string; totp_secret: string; totp_setup_uri: string };
type CreatedInviteResponse = { data: { invite: { id: string; memorial_id: string; status: string; expires_at: string }; claim_token?: string | null } };

class ApiRequestError extends Error {
  constructor(public code: string, message: string, public status: number) { super(message); }
}

async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const response = await fetch(`${API_BASE}${path}`, {
    ...options,
    headers: { 'Content-Type': 'application/json', ...(options.headers ?? {}) },
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = body as ApiErrorBody;
    throw new ApiRequestError(error.error?.code ?? 'REQUEST_FAILED', error.error?.message ?? `请求失败：${response.status}`, response.status);
  }
  return body as T;
}

function App() {
  const [accessToken, setAccessToken] = useState(() => localStorage.getItem(TOKEN_KEY) ?? '');
  const [organizationId, setOrganizationId] = useState(() => localStorage.getItem(ORG_KEY) ?? '');
  const [username, setUsername] = useState('org-admin');
  const [password, setPassword] = useState('Admin@12345');
  const [loginTotp, setLoginTotp] = useState('');
  const [reauthPassword, setReauthPassword] = useState('Admin@12345');
  const [reauthTotp, setReauthTotp] = useState('');
  const [privilegedUntil, setPrivilegedUntil] = useState('');
  const [staff, setStaff] = useState<StaffView[]>([]);
  const [newStaff, setNewStaff] = useState({ username: '', displayName: '', password: '', role: 'ORG_STAFF', storeId: '', requireTotp: false });
  const [oneTimeTotp, setOneTimeTotp] = useState<TotpSetup | null>(null);
  const [storeId, setStoreId] = useState('');
  const [petName, setPetName] = useState('小满');
  const [species, setSpecies] = useState('DOG');
  const [deathDate, setDeathDate] = useState('');
  const [epitaph, setEpitaph] = useState('谢谢你陪我们回家');
  const [createdInvite, setCreatedInvite] = useState<CreatedInviteResponse['data'] | null>(null);
  const [message, setMessage] = useState('等待登录');
  const [busy, setBusy] = useState(false);

  const claimUrl = useMemo(() => createdInvite?.claim_token ? `${window.location.origin}/claim?token=${createdInvite.claim_token}` : '', [createdInvite]);
  const privileged = privilegedUntil ? new Date(privilegedUntil).getTime() > Date.now() : false;
  const authHeaders = (token = accessToken) => ({ Authorization: `Bearer ${token}` });

  function showError(error: unknown, fallback: string) {
    if (error instanceof ApiRequestError) {
      setMessage(error.code === 'REAUTH_REQUIRED' ? `${error.message}，请先完成敏感操作授权` : error.message);
    } else setMessage(error instanceof Error ? error.message : fallback);
  }

  async function login() {
    setBusy(true);
    try {
      const result = await request<TokenResponse>('/api/v1/auth/staff/login', {
        method: 'POST', body: JSON.stringify({ username, password, totp_code: loginTotp || null }),
      });
      localStorage.setItem(TOKEN_KEY, result.data.access_token);
      localStorage.setItem(REFRESH_KEY, result.data.refresh_token);
      localStorage.setItem(ORG_KEY, organizationId);
      setAccessToken(result.data.access_token);
      setPrivilegedUntil('');
      setMessage('登录成功，普通查询已开放；敏感员工操作需再次验证');
      if (organizationId) await loadStaff(result.data.access_token);
    } catch (error) { showError(error, '登录失败'); }
    finally { setBusy(false); }
  }

  async function logout() {
    try { if (accessToken) await request('/api/v1/auth/logout', { method: 'POST', headers: authHeaders() }); } catch { /* clear local state regardless */ }
    localStorage.removeItem(TOKEN_KEY); localStorage.removeItem(REFRESH_KEY);
    setAccessToken(''); setStaff([]); setPrivilegedUntil(''); setOneTimeTotp(null);
    setMessage('已退出后台并撤销当前会话');
  }

  async function reauthenticate() {
    if (!accessToken) return setMessage('请先登录后台账号');
    setBusy(true);
    try {
      const result = await request<{ data: { privileged_until: string } }>('/api/v1/auth/staff/reauth', {
        method: 'POST', headers: authHeaders(), body: JSON.stringify({ password: reauthPassword, totp_code: reauthTotp || null }),
      });
      setPrivilegedUntil(result.data.privileged_until);
      setMessage(`敏感操作已授权，到 ${new Date(result.data.privileged_until).toLocaleTimeString()} 失效`);
    } catch (error) { showError(error, '二次验证失败'); }
    finally { setBusy(false); }
  }

  async function loadStaff(token = accessToken) {
    if (!token || !organizationId) return setMessage('请先登录并填写机构ID');
    try {
      const result = await request<{ data: StaffView[] }>(`/api/v1/organizations/${organizationId}/staff`, { headers: authHeaders(token) });
      setStaff(result.data); setMessage(`已读取 ${result.data.length} 个员工`);
    } catch (error) { showError(error, '读取员工失败'); }
  }

  async function createStaff() {
    if (!accessToken || !organizationId) return setMessage('请先登录并填写机构ID');
    setBusy(true); setOneTimeTotp(null);
    try {
      const result = await request<{ data: { staff: StaffView; totp_secret?: string | null; totp_setup_uri?: string | null } }>(`/api/v1/organizations/${organizationId}/staff`, {
        method: 'POST', headers: authHeaders(), body: JSON.stringify({
          username: newStaff.username, display_name: newStaff.displayName, password: newStaff.password,
          roles: [newStaff.role], store_id: newStaff.storeId || null, require_totp: newStaff.requireTotp,
        }),
      });
      if (result.data.totp_secret && result.data.totp_setup_uri) setOneTimeTotp({ staff_id: result.data.staff.id, totp_secret: result.data.totp_secret, totp_setup_uri: result.data.totp_setup_uri });
      setNewStaff({ username: '', displayName: '', password: '', role: 'ORG_STAFF', storeId: '', requireTotp: false });
      await loadStaff(); setMessage('员工已创建');
    } catch (error) { showError(error, '创建员工失败'); }
    finally { setBusy(false); }
  }

  async function updateRole(member: StaffView, role: string) {
    if (!window.confirm(`确认把 ${member.display_name} 的角色改为 ${role}？目标员工会被强制重新登录。`)) return;
    setBusy(true);
    try {
      await request(`/api/v1/organizations/${organizationId}/staff/${member.id}/roles`, { method: 'PATCH', headers: authHeaders(), body: JSON.stringify({ roles: [role] }) });
      await loadStaff(); setMessage('角色已更新，目标员工现有会话已撤销');
    } catch (error) { showError(error, '角色修改失败'); }
    finally { setBusy(false); }
  }

  async function updateStatus(member: StaffView, status: string) {
    const label = status === 'ACTIVE' ? '恢复' : status === 'FROZEN' ? '冻结' : '标记离职';
    if (!window.confirm(`确认${label} ${member.display_name}？${status === 'ACTIVE' ? '' : '其现有会话会立即失效。'}`)) return;
    setBusy(true);
    try {
      await request(`/api/v1/organizations/${organizationId}/staff/${member.id}/status`, { method: 'PATCH', headers: authHeaders(), body: JSON.stringify({ status }) });
      await loadStaff(); setMessage(`员工状态已更新为 ${status}`);
    } catch (error) { showError(error, '状态修改失败'); }
    finally { setBusy(false); }
  }

  async function resetTotp(member: StaffView) {
    if (!window.confirm(`确认重置 ${member.display_name} 的动态验证码？其现有会话会立即失效。`)) return;
    setBusy(true); setOneTimeTotp(null);
    try {
      const result = await request<{ data: TotpSetup }>(`/api/v1/organizations/${organizationId}/staff/${member.id}/totp/reset`, { method: 'POST', headers: authHeaders() });
      setOneTimeTotp(result.data); await loadStaff(); setMessage('TOTP 已重置；新密钥只显示这一次');
    } catch (error) { showError(error, 'TOTP重置失败'); }
    finally { setBusy(false); }
  }

  async function createInvite() {
    if (!accessToken || !organizationId) return setMessage('请先登录并填写机构ID');
    setBusy(true);
    try {
      const result = await request<CreatedInviteResponse>(`/api/v1/organizations/${organizationId}/memorial-invites`, {
        method: 'POST', headers: { ...authHeaders(), 'Idempotency-Key': `invite-${Date.now()}` },
        body: JSON.stringify({ store_id: storeId || null, name: petName, species, death_date: deathDate || null, epitaph: epitaph || null }),
      });
      setCreatedInvite(result.data); setMessage('邀请已创建，认领链接只显示这一次');
    } catch (error) { showError(error, '创建邀请失败'); }
    finally { setBusy(false); }
  }

  async function copy(value: string, success: string) { await navigator.clipboard.writeText(value); setMessage(success); }

  return <main>
    <aside><strong>宠它一生</strong><span>机构工作台</span><nav><a href="#login">账号</a><a href="#security">敏感授权</a><a href="#staff">员工管理</a><a href="#invite">认领邀请</a></nav><p className="aside-note">员工变更采用短时二次验证窗口。冻结、离职、角色变更和TOTP重置会撤销目标员工会话。</p></aside>
    <section><p className="eyebrow">B2B2C 机构工作台</p><h1>机构建档、员工分权，主人安全认领</h1><p className="lead">普通查询与敏感变更分开授权。TOTP密钥和主人认领令牌都只展示一次，减少凭证长期暴露。</p><div className="status" role="status"><span className={accessToken ? 'dot ok' : 'dot'} />{message}</div>
      <div className="grid">
        <article id="login" className="panel"><b>1. 后台账号</b><label>机构ID<input value={organizationId} onChange={e => setOrganizationId(e.target.value)} placeholder="UUID" /></label><label>用户名<input value={username} onChange={e => setUsername(e.target.value)} /></label><label>密码<input type="password" value={password} onChange={e => setPassword(e.target.value)} /></label><label>登录动态码（按需）<input inputMode="numeric" maxLength={6} value={loginTotp} onChange={e => setLoginTotp(e.target.value)} placeholder="6位" /></label><div className="actions"><button onClick={login} disabled={busy}>登录</button><button className="secondary" onClick={logout}>退出并撤销会话</button></div></article>
        <article id="security" className={`panel security ${privileged ? 'authorized' : ''}`}><b>2. 敏感操作授权</b><p>{privileged ? `已授权至 ${new Date(privilegedUntil).toLocaleTimeString()}` : '创建或变更员工前，需再次验证当前管理员。授权窗口为10分钟。'}</p><label>当前密码<input type="password" value={reauthPassword} onChange={e => setReauthPassword(e.target.value)} /></label><label>当前动态码（按需）<input inputMode="numeric" maxLength={6} value={reauthTotp} onChange={e => setReauthTotp(e.target.value)} placeholder="6位" /></label><button onClick={reauthenticate} disabled={!accessToken || busy}>开启10分钟授权</button></article>
        <article id="staff" className="panel staff-panel wide"><div className="panel-head"><div><b>3. 员工管理</b><p>机构管理员只能授予机构角色，不能创建或操作平台管理员。</p></div><button className="secondary" onClick={() => loadStaff()} disabled={busy}>刷新</button></div>
          <div className="create-staff"><label>用户名<input value={newStaff.username} onChange={e => setNewStaff({ ...newStaff, username: e.target.value })} /></label><label>姓名<input value={newStaff.displayName} onChange={e => setNewStaff({ ...newStaff, displayName: e.target.value })} /></label><label>初始密码<input type="password" value={newStaff.password} onChange={e => setNewStaff({ ...newStaff, password: e.target.value })} /></label><label>角色<select value={newStaff.role} onChange={e => setNewStaff({ ...newStaff, role: e.target.value })}><option value="ORG_STAFF">门店员工</option><option value="ORG_ADMIN">机构管理员</option></select></label><label>门店ID（选填）<input value={newStaff.storeId} onChange={e => setNewStaff({ ...newStaff, storeId: e.target.value })} /></label><label className="check"><input type="checkbox" checked={newStaff.requireTotp} onChange={e => setNewStaff({ ...newStaff, requireTotp: e.target.checked })} />强制动态验证码</label><button onClick={createStaff} disabled={!privileged || busy}>创建员工</button></div>
          {oneTimeTotp && <div className="secret-once"><strong>仅显示一次，请安全交付</strong><span>密钥：<code>{oneTimeTotp.totp_secret}</code></span><textarea readOnly value={oneTimeTotp.totp_setup_uri} /><div className="actions"><button className="secondary" onClick={() => copy(oneTimeTotp.totp_secret, 'TOTP密钥已复制')}>复制密钥</button><button className="secondary" onClick={() => copy(oneTimeTotp.totp_setup_uri, '验证器配置URI已复制')}>复制配置URI</button><button className="secondary" onClick={() => setOneTimeTotp(null)}>我已保存</button></div></div>}
          <div className="staff-list">{staff.length === 0 && <p className="empty">登录后读取员工列表。</p>}{staff.map(member => <article key={member.id} className={`staff-row ${member.status.toLowerCase()}`}><div className="staff-name"><strong>{member.display_name}</strong><span>{member.username}{member.store_id ? ` · 门店 ${member.store_id}` : ''}</span><small>{member.require_totp ? (member.totp_confirmed_at ? 'TOTP 已绑定' : 'TOTP 待绑定') : '未强制TOTP'} · v{member.version}</small></div><label>角色<select value={member.roles[0] ?? 'ORG_STAFF'} disabled={!privileged || busy || member.roles.includes('PLATFORM_ADMIN')} onChange={e => updateRole(member, e.target.value)}><option value="ORG_STAFF">ORG_STAFF</option><option value="ORG_ADMIN">ORG_ADMIN</option>{member.roles.includes('PLATFORM_ADMIN') && <option value="PLATFORM_ADMIN">PLATFORM_ADMIN</option>}</select></label><div className="staff-actions"><span className={`badge ${member.status.toLowerCase()}`}>{member.status}</span><button className="secondary small" onClick={() => resetTotp(member)} disabled={!privileged || busy || member.roles.includes('PLATFORM_ADMIN')}>重置TOTP</button>{member.status !== 'ACTIVE' && <button className="secondary small" onClick={() => updateStatus(member, 'ACTIVE')} disabled={!privileged || busy || member.roles.includes('PLATFORM_ADMIN')}>恢复</button>}{member.status === 'ACTIVE' && <button className="warning small" onClick={() => updateStatus(member, 'FROZEN')} disabled={!privileged || busy || member.roles.includes('PLATFORM_ADMIN')}>冻结</button>}{member.status !== 'LEFT' && <button className="danger small" onClick={() => updateStatus(member, 'LEFT')} disabled={!privileged || busy || member.roles.includes('PLATFORM_ADMIN')}>离职</button>}</div></article>)}</div>
        </article>
        <article id="invite" className="panel invite-panel wide"><b>4. 创建主人认领邀请</b><div className="form-grid"><label>门店ID（选填）<input value={storeId} onChange={e => setStoreId(e.target.value)} /></label><label>宠物名<input value={petName} onChange={e => setPetName(e.target.value)} /></label><label>类型<select value={species} onChange={e => setSpecies(e.target.value)}><option value="DOG">狗狗</option><option value="CAT">猫咪</option><option value="RABBIT">兔兔</option><option value="OTHER">其他</option></select></label><label>离世日期<input type="date" value={deathDate} onChange={e => setDeathDate(e.target.value)} /></label><label className="full">寄语<textarea value={epitaph} onChange={e => setEpitaph(e.target.value)} /></label></div><button onClick={createInvite} disabled={busy}>生成认领链接</button>{createdInvite && <div className="result"><small>{createdInvite.invite.status} · {new Date(createdInvite.invite.expires_at).toLocaleString()}到期</small><code>{claimUrl || '令牌不会在幂等重放中再次返回'}</code><button className="secondary" onClick={() => copy(claimUrl, '认领链接已复制')} disabled={!claimUrl}>复制链接</button></div>}</article>
      </div>
    </section>
  </main>;
}

createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>);
