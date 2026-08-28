import { StrictMode, useEffect, useMemo, useState } from 'react';
import { createRoot } from 'react-dom/client';
import './style.css';

const API_BASE = import.meta.env.VITE_API_BASE_URL ?? '';
const OWNER_TOKEN_KEY = 'itsheaven.owner.accessToken';

type ApiError = {
  error?: {
    code?: string;
    message?: string;
  };
};

type TokenResponse = {
  data: {
    access_token: string;
  };
};

type Memorial = {
  id: string;
  status: string;
  source_type?: string;
  privacy: string;
  plan: string;
  retention_until: string;
  pet: {
    name: string;
    species: string;
    breed?: string | null;
    sex?: string | null;
    birth_date?: string | null;
    death_date?: string | null;
    epitaph?: string | null;
  };
};

type MediaAsset = {
  id: string;
  media_type: string;
  object_key: string;
  content_type: string;
  byte_size: number;
  status: string;
  moderation_status: string;
  moderation_risk_level?: string | null;
  rejection_reason?: string | null;
  moderated_at?: string | null;
  cover: boolean;
  created_at: string;
};

type MediaUploadIntent = {
  id: string;
  object_key: string;
  storage_provider: string;
  upload_url: string;
  upload_headers: Record<string, string>;
  completion_proof: string;
  expires_at: string;
  status: string;
};

type MemorialEntry = {
  id: string;
  entry_type: string;
  title?: string | null;
  body: string;
  occurred_on?: string | null;
  status: string;
  moderation_status: string;
  moderation_risk_level?: string | null;
  rejection_reason?: string | null;
  media: MediaAsset[];
  created_at: string;
};

type ShareLink = {
  id: string;
  scope: string;
  expires_at?: string | null;
  revoked_at?: string | null;
  status: string;
  created_at: string;
};

type OwnerVisitorMessage = {
  id: string;
  nickname: string;
  body: string;
  status: string;
  moderation_risk_level?: string | null;
  rejection_reason?: string | null;
  report_count: number;
  created_at: string;
};

type PublicMemorial = {
  scope: string;
  expires_at?: string | null;
  pet: {
    name: string;
    species: string;
    breed?: string | null;
    birth_date?: string | null;
    death_date?: string | null;
    epitaph?: string | null;
    cover_url?: string | null;
  };
  entries: Array<{
    id: string;
    entry_type: string;
    title?: string | null;
    body: string;
    occurred_on?: string | null;
    created_at: string;
    media: Array<{ id: string; media_type: string; url: string }>;
  }>;
  interactions: {
    candle_count: number;
    messages: Array<{
      id: string;
      nickname: string;
      body: string;
      created_at: string;
    }>;
  };
};

type ClaimResponse = {
  data: {
    invite: {
      id: string;
      status: string;
      claimed_at?: string | null;
    };
    memorial: Memorial;
  };
};

type EditForm = {
  name: string;
  species: string;
  breed: string;
  sex: string;
  birthDate: string;
  deathDate: string;
  epitaph: string;
};

type MediaForm = {
  mediaType: string;
  originalFilename: string;
  contentType: string;
  byteSize: string;
};

type EntryForm = {
  entryType: string;
  title: string;
  body: string;
  occurredOn: string;
  mediaId: string;
};

async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const response = await fetch(`${API_BASE}${path}`, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      ...(options.headers ?? {}),
    },
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = body as ApiError;
    throw new Error(error.error?.message || error.error?.code || `请求失败：${response.status}`);
  }
  return body as T;
}

function App() {
  const shareToken = useMemo(() => {
    const pathMatch = window.location.pathname.match(/^\/s\/([^/]+)$/);
    return pathMatch?.[1] ?? new URLSearchParams(window.location.search).get('share_token') ?? '';
  }, []);
  const initialToken = new URLSearchParams(window.location.search).get('token') ?? '';
  const [claimToken, setClaimToken] = useState(initialToken);
  const [loginCode, setLoginCode] = useState(() => `claim-${Date.now()}`);
  const [nickname, setNickname] = useState('纪念主人');
  const [accessToken, setAccessToken] = useState(() => localStorage.getItem(OWNER_TOKEN_KEY) ?? '');
  const [memorial, setMemorial] = useState<Memorial | null>(null);
  const [editForm, setEditForm] = useState<EditForm>(() => emptyEditForm());
  const [mediaForm, setMediaForm] = useState<MediaForm>(() => emptyMediaForm());
  const [selectedFile, setSelectedFile] = useState<File | null>(null);
  const [lastUploadIntent, setLastUploadIntent] = useState<MediaUploadIntent | null>(null);
  const [entryForm, setEntryForm] = useState<EntryForm>(() => emptyEntryForm());
  const [mediaList, setMediaList] = useState<MediaAsset[]>([]);
  const [entries, setEntries] = useState<MemorialEntry[]>([]);
  const [editingEntryId, setEditingEntryId] = useState<string | null>(null);
  const [shareScope, setShareScope] = useState('VIEW_ONLY');
  const [shareExpiration, setShareExpiration] = useState('7D');
  const [shareLinks, setShareLinks] = useState<ShareLink[]>([]);
  const [ownerVisitorMessages, setOwnerVisitorMessages] = useState<OwnerVisitorMessage[]>([]);
  const [lastShareUrl, setLastShareUrl] = useState('');
  const [publicMemorial, setPublicMemorial] = useState<PublicMemorial | null>(null);
  const [publicError, setPublicError] = useState('');
  const [guestToken, setGuestToken] = useState('');
  const [visitorNickname, setVisitorNickname] = useState('');
  const [visitorMessage, setVisitorMessage] = useState('');
  const [visitorNotice, setVisitorNotice] = useState('');
  const [message, setMessage] = useState(initialToken ? '检测到认领凭证，请登录后认领' : '等待分享链接或手动输入认领凭证');
  const [busy, setBusy] = useState(false);

  const speciesLabel = useMemo(() => {
    const species = memorial?.pet.species;
    return species === 'DOG' ? '狗狗' : species === 'CAT' ? '猫咪' : species || '宠物';
  }, [memorial]);

  useEffect(() => {
    if (!shareToken) return;
    request<{ data: PublicMemorial }>(`/api/v1/public/shares/${encodeURIComponent(shareToken)}`)
      .then(async (result) => {
        setPublicMemorial(result.data);
        if (result.data.scope !== 'VIEW_COMMENT') return;
        const storageKey = `itsheaven.guest.${shareToken}`;
        const existing = sessionStorage.getItem(storageKey);
        if (existing) {
          setGuestToken(existing);
          return;
        }
        const session = await request<{ data: { guest_token: string } }>(
          `/api/v1/public/shares/${encodeURIComponent(shareToken)}/guest-sessions`,
          { method: 'POST' },
        );
        sessionStorage.setItem(storageKey, session.data.guest_token);
        setGuestToken(session.data.guest_token);
      })
      .catch((error) => setPublicError(error instanceof Error ? error.message : '分享链接不可用'));
  }, [shareToken]);

  async function reloadPublicMemorial() {
    const result = await request<{ data: PublicMemorial }>(`/api/v1/public/shares/${encodeURIComponent(shareToken)}`);
    setPublicMemorial(result.data);
  }

  async function offerVisitorCandle() {
    if (!guestToken) return;
    setBusy(true);
    try {
      const result = await request<{ data: { candle_count: number; already_offered_today: boolean } }>(
        '/api/v1/public/interactions/candles',
        { method: 'POST', headers: { 'X-Guest-Session': guestToken } },
      );
      await reloadPublicMemorial();
      setVisitorNotice(result.data.already_offered_today ? '今天已经为它点过烛了，心意一直都在。' : '烛光已点亮，谢谢你来记得它。');
    } catch (error) {
      setVisitorNotice(error instanceof Error ? error.message : '点烛失败');
    } finally {
      setBusy(false);
    }
  }

  async function submitVisitorMessage() {
    if (!guestToken || !visitorMessage.trim()) return;
    setBusy(true);
    try {
      await request('/api/v1/public/interactions/messages', {
        method: 'POST',
        headers: { 'X-Guest-Session': guestToken },
        body: JSON.stringify({ nickname: visitorNickname || null, body: visitorMessage }),
      });
      setVisitorMessage('');
      setVisitorNotice('留言已提交，审核通过后会出现在纪念页。');
    } catch (error) {
      setVisitorNotice(error instanceof Error ? error.message : '留言失败');
    } finally {
      setBusy(false);
    }
  }

  async function reportVisitorMessage(messageId: string) {
    if (!guestToken || !window.confirm('确认举报这条留言吗？')) return;
    try {
      await request(`/api/v1/public/interactions/messages/${messageId}/reports`, {
        method: 'POST',
        headers: { 'X-Guest-Session': guestToken },
        body: JSON.stringify({ reason: '访客举报' }),
      });
      setVisitorNotice('已收到举报，我们会重新审核这条留言。');
      await reloadPublicMemorial();
    } catch (error) {
      setVisitorNotice(error instanceof Error ? error.message : '举报失败');
    }
  }

  async function loginOwner() {
    setBusy(true);
    setMessage('正在模拟小程序登录…');
    try {
      const result = await request<TokenResponse>('/api/v1/auth/wechat-miniapp/login', {
        method: 'POST',
        body: JSON.stringify({ code: loginCode, nickname }),
      });
      localStorage.setItem(OWNER_TOKEN_KEY, result.data.access_token);
      setAccessToken(result.data.access_token);
      setMessage('登录成功，现在可以认领纪念空间');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '登录失败');
    } finally {
      setBusy(false);
    }
  }

  async function claim() {
    if (!accessToken) {
      setMessage('请先登录主人账号');
      return;
    }
    if (!claimToken) {
      setMessage('请先输入认领凭证');
      return;
    }
    setBusy(true);
    setMessage('正在认领纪念空间…');
    try {
      const result = await request<ClaimResponse>('/api/v1/memorial-invites/claim', {
        method: 'POST',
        headers: { Authorization: `Bearer ${accessToken}` },
        body: JSON.stringify({ claim_token: claimToken }),
      });
      applyMemorial(result.data.memorial);
      await Promise.all([loadContent(result.data.memorial.id), loadShares(result.data.memorial.id)]);
      setMessage('认领成功，这个纪念空间已经归属到当前主人账号');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '认领失败');
    } finally {
      setBusy(false);
    }
  }

  async function reloadMemorial() {
    if (!accessToken || !memorial) return;
    setBusy(true);
    setMessage('正在读取纪念空间…');
    try {
      const result = await request<{ data: Memorial }>(`/api/v1/memorials/${memorial.id}`, {
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      applyMemorial(result.data);
      await loadContent(result.data.id);
      await loadShares(result.data.id);
      setMessage('已从主人纪念空间接口重新读取');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '读取失败');
    } finally {
      setBusy(false);
    }
  }

  async function saveMemorial() {
    if (!accessToken || !memorial) return;
    setBusy(true);
    setMessage('正在保存纪念空间资料…');
    try {
      const result = await request<{ data: Memorial }>(`/api/v1/memorials/${memorial.id}`, {
        method: 'PATCH',
        headers: { Authorization: `Bearer ${accessToken}` },
        body: JSON.stringify({
          name: editForm.name,
          species: editForm.species,
          breed: editForm.breed || null,
          sex: editForm.sex || null,
          birth_date: editForm.birthDate || null,
          death_date: editForm.deathDate || null,
          epitaph: editForm.epitaph || null,
        }),
      });
      applyMemorial(result.data);
      setMessage('资料已保存，密文存储已由服务端处理');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '保存失败');
    } finally {
      setBusy(false);
    }
  }

  function applyMemorial(next: Memorial) {
    setMemorial(next);
    setEditForm({
      name: next.pet.name ?? '',
      species: next.pet.species ?? 'DOG',
      breed: next.pet.breed ?? '',
      sex: next.pet.sex ?? '',
      birthDate: next.pet.birth_date ?? '',
      deathDate: next.pet.death_date ?? '',
      epitaph: next.pet.epitaph ?? '',
    });
  }

  async function uploadMedia() {
    if (!accessToken || !memorial) return;
    if (!mediaForm.originalFilename || !mediaForm.contentType) {
      setMessage('请先选择文件或填写文件名和Content-Type');
      return;
    }
    setBusy(true);
    setMessage('正在申请直传凭证…');
    try {
      const prepared = await request<{ data: MediaUploadIntent }>(`/api/v1/memorials/${memorial.id}/media/upload-intents`, {
        method: 'POST',
        headers: { Authorization: `Bearer ${accessToken}` },
        body: JSON.stringify({
          media_type: mediaForm.mediaType,
          original_filename: mediaForm.originalFilename || null,
          content_type: mediaForm.contentType,
          byte_size: Number(mediaForm.byteSize || 0),
        }),
      });
      setLastUploadIntent(prepared.data);
      if (/^https?:\/\//.test(prepared.data.upload_url)) {
        if (!selectedFile) throw new Error('云存储直传需要先选择本地文件');
        setMessage('正在直传到对象存储…');
        const uploadResponse = await fetch(prepared.data.upload_url, {
          method: 'PUT',
          headers: prepared.data.upload_headers,
          body: selectedFile,
        });
        if (!uploadResponse.ok) throw new Error(`对象存储上传失败：${uploadResponse.status}`);
      }
      setMessage('上传完成，正在校验并创建媒体资产…');
      await request<{ data: MediaAsset }>(`/api/v1/memorials/${memorial.id}/media/upload-intents/${prepared.data.id}/complete`, {
        method: 'POST',
        headers: { Authorization: `Bearer ${accessToken}` },
        body: JSON.stringify({ completion_proof: prepared.data.completion_proof }),
      });
      setMediaForm(emptyMediaForm());
      setSelectedFile(null);
      await loadContent(memorial.id);
      setMessage(prepared.data.storage_provider === 'local'
        ? '本地模拟直传已完成，媒体审核任务已入队'
        : '媒体直传完成，审核任务已入队');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '媒体上传失败');
    } finally {
      setBusy(false);
    }
  }

  async function createEntry() {
    if (!accessToken || !memorial) return;
    if (!entryForm.body) {
      setMessage('请先写一段想记录的话');
      return;
    }
    setBusy(true);
    setMessage('正在发布时间线…');
    try {
      const path = editingEntryId
        ? `/api/v1/memorials/${memorial.id}/entries/${editingEntryId}`
        : `/api/v1/memorials/${memorial.id}/entries`;
      await request<{ data: MemorialEntry }>(path, {
        method: editingEntryId ? 'PATCH' : 'POST',
        headers: { Authorization: `Bearer ${accessToken}` },
        body: JSON.stringify({
          entry_type: entryForm.entryType,
          title: entryForm.title || null,
          body: entryForm.body,
          occurred_on: entryForm.occurredOn || null,
          media_ids: entryForm.mediaId ? [entryForm.mediaId] : [],
        }),
      });
      setEntryForm(emptyEntryForm());
      setEditingEntryId(null);
      await loadContent(memorial.id);
      setMessage(editingEntryId ? '时间线已更新，正文已重新密文存储' : '时间线已发布，正文已由服务端密文存储');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '时间线发布失败');
    } finally {
      setBusy(false);
    }
  }

  function editEntry(entry: MemorialEntry) {
    setEditingEntryId(entry.id);
    setEntryForm({
      entryType: entry.entry_type,
      title: entry.title ?? '',
      body: entry.body,
      occurredOn: entry.occurred_on ?? '',
      mediaId: entry.media[0]?.id ?? '',
    });
    setMessage('已载入时间线内容，修改后保存即可');
  }

  async function deleteEntry(entryId: string) {
    if (!accessToken || !memorial || !window.confirm('确认删除这条时间线吗？')) return;
    setBusy(true);
    try {
      await request<void>(`/api/v1/memorials/${memorial.id}/entries/${entryId}`, {
        method: 'DELETE',
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      if (editingEntryId === entryId) {
        setEditingEntryId(null);
        setEntryForm(emptyEntryForm());
      }
      await loadContent(memorial.id);
      setMessage('时间线已删除');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '删除失败');
    } finally {
      setBusy(false);
    }
  }

  async function setCover(mediaId: string) {
    if (!accessToken || !memorial) return;
    setBusy(true);
    try {
      await request<{ data: MediaAsset }>(`/api/v1/memorials/${memorial.id}/media/${mediaId}/cover`, {
        method: 'PUT',
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      await loadContent(memorial.id);
      setMessage('纪念空间封面已更新');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '封面设置失败');
    } finally {
      setBusy(false);
    }
  }

  async function deleteMedia(mediaId: string) {
    if (!accessToken || !memorial || !window.confirm('确认删除这个媒体吗？相关时间线会解除引用。')) return;
    setBusy(true);
    try {
      await request<void>(`/api/v1/memorials/${memorial.id}/media/${mediaId}`, {
        method: 'DELETE',
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      await loadContent(memorial.id);
      setMessage('媒体已移除，存储对象清理任务已提交');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '媒体删除失败');
    } finally {
      setBusy(false);
    }
  }

  async function loadContent(memorialId = memorial?.id) {
    if (!accessToken || !memorialId) return;
    const [mediaResult, entryResult, visitorMessageResult] = await Promise.all([
      request<{ data: MediaAsset[] }>(`/api/v1/memorials/${memorialId}/media`, {
        headers: { Authorization: `Bearer ${accessToken}` },
      }),
      request<{ data: MemorialEntry[] }>(`/api/v1/memorials/${memorialId}/entries`, {
        headers: { Authorization: `Bearer ${accessToken}` },
      }),
      request<{ data: OwnerVisitorMessage[] }>(`/api/v1/memorials/${memorialId}/visitor-messages`, {
        headers: { Authorization: `Bearer ${accessToken}` },
      }),
    ]);
    setMediaList(mediaResult.data);
    setEntries(entryResult.data);
    setOwnerVisitorMessages(visitorMessageResult.data);
  }

  async function deleteVisitorMessage(messageId: string) {
    if (!accessToken || !memorial || !window.confirm('确认删除这条访客留言吗？')) return;
    try {
      await request<void>(`/api/v1/memorials/${memorial.id}/visitor-messages/${messageId}`, {
        method: 'DELETE',
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      await loadContent(memorial.id);
      setMessage('访客留言已删除，公开页立即不可见');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '留言删除失败');
    }
  }

  async function loadShares(memorialId = memorial?.id) {
    if (!accessToken || !memorialId) return;
    const result = await request<{ data: ShareLink[] }>(`/api/v1/memorials/${memorialId}/share-links`, {
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    setShareLinks(result.data);
  }

  async function createShareLink() {
    if (!accessToken || !memorial) return;
    setBusy(true);
    try {
      const result = await request<{ data: ShareLink & { token: string; path: string } }>(`/api/v1/memorials/${memorial.id}/share-links`, {
        method: 'POST',
        headers: { Authorization: `Bearer ${accessToken}` },
        body: JSON.stringify({ scope: shareScope, expiration: shareExpiration }),
      });
      const url = `${window.location.origin}${result.data.path}`;
      setLastShareUrl(url);
      await loadShares(memorial.id);
      setMessage('分享链接已创建。原始令牌只显示这一次，请立即复制。');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '分享链接创建失败');
    } finally {
      setBusy(false);
    }
  }

  async function revokeShareLink(linkId: string) {
    if (!accessToken || !memorial || !window.confirm('撤销后旧链接会立即失效，确认撤销吗？')) return;
    setBusy(true);
    try {
      await request<void>(`/api/v1/memorials/${memorial.id}/share-links/${linkId}`, {
        method: 'DELETE',
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      await loadShares(memorial.id);
      setLastShareUrl('');
      setMessage('分享链接已撤销，旧入口现在无法访问');
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '撤销失败');
    } finally {
      setBusy(false);
    }
  }

  if (shareToken) {
    return (
      <main className="page public-page">
        <header><span className="mark">宠它一生</span><span className="tag">亲友纪念页</span></header>
        {!publicMemorial && !publicError && <section className="memorial"><div className="notice">正在打开纪念空间…</div></section>}
        {publicError && <section className="memorial"><h1>这个分享入口已不可用</h1><div className="notice">{publicError}</div></section>}
        {publicMemorial && (
          <section className="memorial public-memorial">
            <div className="halo" aria-hidden="true">🐾</div>
            <p className="eyebrow">一段被好好记住的生命</p>
            <h1>{publicMemorial.pet.name} 的纪念空间</h1>
            {publicMemorial.pet.epitaph && <p className="intro">{publicMemorial.pet.epitaph}</p>}
            <div className="candle-card">
              <span className="candle-flame" aria-hidden="true">🕯️</span>
              <strong>{publicMemorial.interactions.candle_count} 束烛光</strong>
              {publicMemorial.scope === 'VIEW_COMMENT' && (
                <button type="button" className="secondary small" onClick={offerVisitorCandle} disabled={!guestToken || busy}>
                  为它点一束烛光
                </button>
              )}
            </div>
            <div className="timeline public-timeline">
              {publicMemorial.entries.length === 0 && <p className="empty">主人还没有公开已审核通过的回忆。</p>}
              {publicMemorial.entries.map((entry) => (
                <article key={entry.id} className="timeline-item">
                  <time>{entry.occurred_on || new Date(entry.created_at).toLocaleDateString()}</time>
                  {entry.title && <h3>{entry.title}</h3>}
                  <p>{entry.body}</p>
                  {entry.media.map((media) => (
                    <p key={media.id} className="public-media">{media.media_type === 'IMAGE' ? '照片' : '视频'} · 已通过内容审核</p>
                  ))}
                </article>
              ))}
            </div>
            {publicMemorial.scope === 'VIEW_COMMENT' && (
              <section className="visitor-interactions">
                <div className="visitor-message-form">
                  <p className="eyebrow">留下一句话</p>
                  <input
                    value={visitorNickname}
                    onChange={(event) => setVisitorNickname(event.target.value)}
                    maxLength={20}
                    placeholder="你的称呼（选填）"
                  />
                  <textarea
                    value={visitorMessage}
                    onChange={(event) => setVisitorMessage(event.target.value)}
                    maxLength={300}
                    placeholder="写下想对它或主人说的话"
                  />
                  <button type="button" onClick={submitVisitorMessage} disabled={!guestToken || !visitorMessage.trim() || busy}>
                    提交留言
                  </button>
                  <p className="hint">留言会先经过内容审核，审核通过后公开显示。</p>
                </div>
                {visitorNotice && <div className="notice" role="status">{visitorNotice}</div>}
                <div className="visitor-message-list">
                  <h2>亲友留言</h2>
                  {publicMemorial.interactions.messages.length === 0 && <p className="empty">还没有公开留言。</p>}
                  {publicMemorial.interactions.messages.map((item) => (
                    <article key={item.id} className="visitor-message">
                      <div><strong>{item.nickname}</strong><time>{new Date(item.created_at).toLocaleDateString()}</time></div>
                      <p>{item.body}</p>
                      <button type="button" className="text-button" onClick={() => reportVisitorMessage(item.id)}>举报</button>
                    </article>
                  ))}
                </div>
              </section>
            )}
            <p className="hint">此页面仅能通过主人分享的有效链接访问，不会被公开检索。</p>
          </section>
        )}
      </main>
    );
  }

  return (
    <main className="page">
      <header>
        <span className="mark">宠它一生</span>
        <span className="tag">{accessToken ? '主人已登录' : '主人认领入口'}</span>
      </header>

      <section className="memorial" aria-labelledby="pet-name">
        <div className="halo" aria-hidden="true">🐾</div>
        <p className="eyebrow">把机构记录交还给主人</p>
        <h1 id="pet-name">{memorial ? `${memorial.pet.name} 的纪念空间` : '认领一段被好好记住的生命'}</h1>
        <p className="intro">
          {memorial
            ? `这是一份来自机构的${speciesLabel}纪念档案，已经归属到当前主人账号。`
            : '输入机构给出的认领凭证，登录后即可把待认领纪念空间绑定到自己的账号。'}
        </p>

        <div className="notice" role="status">{message}</div>

        {!memorial && (
          <div className="claim-card">
            <label>
              认领凭证
              <input value={claimToken} onChange={(event) => setClaimToken(event.target.value)} placeholder="机构链接中的 token" />
            </label>
            <label>
              本地登录 code
              <input value={loginCode} onChange={(event) => setLoginCode(event.target.value)} />
            </label>
            <label>
              昵称
              <input value={nickname} onChange={(event) => setNickname(event.target.value)} />
            </label>
            <div className="actions">
              <button type="button" onClick={loginOwner} disabled={busy}>登录主人账号</button>
              <button type="button" className="secondary" onClick={claim} disabled={busy}>认领纪念空间</button>
            </div>
            <p className="hint">生产环境会由小程序 `wx.login` 提供 code；这里保留输入框，方便本地调试。</p>
          </div>
        )}

        {memorial && (
          <article className="pet-card">
            <span>{speciesLabel}</span>
            <h2>{memorial.pet.name}</h2>
            {memorial.pet.death_date && <p>离世日期：{memorial.pet.death_date}</p>}
            {memorial.pet.epitaph && <blockquote>{memorial.pet.epitaph}</blockquote>}
            <dl>
              <div><dt>状态</dt><dd>{memorial.status}</dd></div>
              <div><dt>套餐</dt><dd>{memorial.plan}</dd></div>
              <div><dt>保留至</dt><dd>{new Date(memorial.retention_until).toLocaleDateString()}</dd></div>
            </dl>
            <div className="edit-panel">
              <p className="edit-title">补充纪念资料</p>
              <label>
                宠物名
                <input value={editForm.name} onChange={(event) => setEditForm({ ...editForm, name: event.target.value })} />
              </label>
              <div className="edit-grid">
                <label>
                  类型
                  <select value={editForm.species} onChange={(event) => setEditForm({ ...editForm, species: event.target.value })}>
                    <option value="DOG">狗狗</option>
                    <option value="CAT">猫咪</option>
                    <option value="RABBIT">兔兔</option>
                    <option value="OTHER">其他</option>
                  </select>
                </label>
                <label>
                  品种
                  <input value={editForm.breed} onChange={(event) => setEditForm({ ...editForm, breed: event.target.value })} />
                </label>
                <label>
                  性别
                  <select value={editForm.sex} onChange={(event) => setEditForm({ ...editForm, sex: event.target.value })}>
                    <option value="">暂不填写</option>
                    <option value="MALE">男孩</option>
                    <option value="FEMALE">女孩</option>
                    <option value="UNKNOWN">不确定</option>
                  </select>
                </label>
                <label>
                  生日
                  <input type="date" value={editForm.birthDate} onChange={(event) => setEditForm({ ...editForm, birthDate: event.target.value })} />
                </label>
                <label>
                  离世日期
                  <input type="date" value={editForm.deathDate} onChange={(event) => setEditForm({ ...editForm, deathDate: event.target.value })} />
                </label>
              </div>
              <label>
                想对TA说
                <textarea value={editForm.epitaph} onChange={(event) => setEditForm({ ...editForm, epitaph: event.target.value })} />
              </label>
              <div className="actions">
                <button type="button" onClick={saveMemorial} disabled={busy}>保存资料</button>
                <button type="button" className="secondary" onClick={reloadMemorial} disabled={busy}>重新读取</button>
              </div>
            </div>

            <div className="content-panel">
              <p className="edit-title">照片与时间线</p>
              <div className="content-grid">
                <section className="mini-card">
                  <h3>上传媒体</h3>
                  <label>
                    类型
                    <select value={mediaForm.mediaType} onChange={(event) => setMediaForm({ ...mediaForm, mediaType: event.target.value })}>
                      <option value="IMAGE">照片</option>
                      <option value="VIDEO">视频</option>
                    </select>
                  </label>
                  <label>
                    选择文件
                    <input type="file" accept={mediaForm.mediaType === 'IMAGE' ? 'image/*' : 'video/*'} onChange={(event) => {
                      const file = event.target.files?.[0] ?? null;
                      setSelectedFile(file);
                      if (file) setMediaForm({
                        ...mediaForm,
                        originalFilename: file.name,
                        contentType: file.type || mediaForm.contentType,
                        byteSize: String(file.size),
                      });
                    }} />
                  </label>
                  <label>
                    原文件名
                    <input value={mediaForm.originalFilename} onChange={(event) => setMediaForm({ ...mediaForm, originalFilename: event.target.value })} placeholder="第一次回家.jpg" />
                  </label>
                  <label>
                    Content-Type
                    <input value={mediaForm.contentType} onChange={(event) => setMediaForm({ ...mediaForm, contentType: event.target.value })} />
                  </label>
                  <label>
                    大小 bytes
                    <input type="number" min="0" value={mediaForm.byteSize} onChange={(event) => setMediaForm({ ...mediaForm, byteSize: event.target.value })} />
                  </label>
                  <button type="button" onClick={uploadMedia} disabled={busy}>申请直传并完成上传</button>
                  {lastUploadIntent && (
                    <p className="upload-note">
                      最近对象键：{lastUploadIntent.object_key}<br />
                      凭证有效至：{new Date(lastUploadIntent.expires_at).toLocaleTimeString()}
                    </p>
                  )}
                </section>

                <section className="mini-card">
                  <h3>写一条时间线</h3>
                  <label>
                    类型
                    <select value={entryForm.entryType} onChange={(event) => setEntryForm({ ...entryForm, entryType: event.target.value })}>
                      <option value="NOTE">想念札记</option>
                      <option value="MILESTONE">生命节点</option>
                    </select>
                  </label>
                  <label>
                    标题
                    <input value={entryForm.title} onChange={(event) => setEntryForm({ ...entryForm, title: event.target.value })} placeholder="第一次回家" />
                  </label>
                  <label>
                    日期
                    <input type="date" value={entryForm.occurredOn} onChange={(event) => setEntryForm({ ...entryForm, occurredOn: event.target.value })} />
                  </label>
                  <label>
                    关联媒体
                    <select value={entryForm.mediaId} onChange={(event) => setEntryForm({ ...entryForm, mediaId: event.target.value })}>
                      <option value="">不关联</option>
                      {mediaList.map((media) => (
                        <option key={media.id} value={media.id}>{media.object_key}</option>
                      ))}
                    </select>
                  </label>
                  <label>
                    正文
                    <textarea value={entryForm.body} onChange={(event) => setEntryForm({ ...entryForm, body: event.target.value })} placeholder="写下你想留住的一刻…" />
                  </label>
                  <button type="button" onClick={createEntry} disabled={busy}>{editingEntryId ? '保存修改' : '发布时间线'}</button>
                  {editingEntryId && (
                    <button type="button" className="secondary" onClick={() => {
                      setEditingEntryId(null);
                      setEntryForm(emptyEntryForm());
                    }}>取消编辑</button>
                  )}
                </section>
              </div>

              <div className="media-manager">
                {mediaList.map((media) => (
                  <article key={media.id} className={`media-row ${media.moderation_status.toLowerCase()}`}>
                    <div>
                      <strong>{media.cover ? '封面 · ' : ''}{media.object_key}</strong>
                      <p>{media.media_type} · {media.status} · 审核 {media.moderation_status}{media.moderation_risk_level ? ` / ${media.moderation_risk_level}` : ''}</p>
                      {media.rejection_reason && <p className="rejection">未通过原因：{media.rejection_reason}</p>}
                    </div>
                    <div className="row-actions">
                      {media.media_type === 'IMAGE' && media.status === 'READY' && media.moderation_status === 'PASSED' && !media.cover && (
                        <button type="button" className="secondary small" onClick={() => setCover(media.id)} disabled={busy}>设为封面</button>
                      )}
                      <button type="button" className="danger small" onClick={() => deleteMedia(media.id)} disabled={busy}>删除</button>
                    </div>
                  </article>
                ))}
              </div>

              <div className="timeline-head">
                <span>已登记媒体 {mediaList.length} 个，时间线 {entries.length} 条</span>
                <button type="button" className="secondary small" onClick={() => loadContent()} disabled={busy}>刷新内容</button>
              </div>
              <div className="timeline">
                {entries.length === 0 && <p className="empty">还没有时间线。可以先登记一张照片，再写下第一段回忆。</p>}
                {entries.map((entry) => (
                  <article key={entry.id} className="timeline-item">
                    <time>{entry.occurred_on || new Date(entry.created_at).toLocaleDateString()}</time>
                    <span className={`moderation-badge ${entry.moderation_status.toLowerCase()}`}>审核 {entry.moderation_status}</span>
                    {entry.title && <h3>{entry.title}</h3>}
                    <p>{entry.body}</p>
                    {entry.rejection_reason && <p className="rejection">未通过原因：{entry.rejection_reason}</p>}
                    <div className="row-actions">
                      <button type="button" className="secondary small" onClick={() => editEntry(entry)} disabled={busy}>编辑</button>
                      <button type="button" className="danger small" onClick={() => deleteEntry(entry.id)} disabled={busy}>删除</button>
                    </div>
                    {entry.media.length > 0 && (
                      <ul>
                        {entry.media.map((media) => (
                          <li key={media.id}>{media.media_type} · {media.object_key} · {media.moderation_status}</li>
                        ))}
                      </ul>
                    )}
                  </article>
                ))}
              </div>
            </div>

            <div className="content-panel share-panel">
              <p className="edit-title">隐私与分享</p>
              <div className="content-grid">
                <section className="mini-card">
                  <h3>创建亲友链接</h3>
                  <label>权限
                    <select value={shareScope} onChange={(event) => setShareScope(event.target.value)}>
                      <option value="VIEW_ONLY">仅查看</option>
                      <option value="VIEW_COMMENT">查看、点烛与留言</option>
                    </select>
                  </label>
                  <label>有效期
                    <select value={shareExpiration} onChange={(event) => setShareExpiration(event.target.value)}>
                      <option value="24H">24小时</option>
                      <option value="7D">7天</option>
                      <option value="30D">30天</option>
                      <option value="PERMANENT">长期有效</option>
                    </select>
                  </label>
                  <button type="button" onClick={createShareLink} disabled={busy}>生成分享链接</button>
                  {lastShareUrl && <div className="share-once"><strong>仅显示一次</strong><input readOnly value={lastShareUrl} onFocus={(event) => event.currentTarget.select()} /></div>}
                </section>
                <section className="mini-card">
                  <h3>已创建链接</h3>
                  {shareLinks.length === 0 && <p className="empty">还没有分享链接，空间保持私密。</p>}
                  {shareLinks.map((link) => (
                    <div key={link.id} className="share-row">
                      <span>{link.scope} · {link.status}{link.expires_at ? ` · ${new Date(link.expires_at).toLocaleDateString()}到期` : ''}</span>
                      {link.status === 'ACTIVE' && <button type="button" className="danger small" onClick={() => revokeShareLink(link.id)} disabled={busy}>撤销</button>}
                    </div>
                  ))}
                  <button type="button" className="secondary small" onClick={() => loadShares()} disabled={busy}>刷新链接状态</button>
                </section>
              </div>
              <section className="mini-card owner-message-manager">
                <h3>访客留言管理</h3>
                {ownerVisitorMessages.length === 0 && <p className="empty">还没有访客留言。</p>}
                {ownerVisitorMessages.map((item) => (
                  <div key={item.id} className="share-row">
                    <span>
                      <strong>{item.nickname}</strong> · {item.status} · 举报 {item.report_count} 次<br />
                      {item.body}
                    </span>
                    <button type="button" className="danger small" onClick={() => deleteVisitorMessage(item.id)}>删除</button>
                  </div>
                ))}
              </section>
            </div>
          </article>
        )}
      </section>
    </main>
  );
}

function emptyEditForm(): EditForm {
  return {
    name: '',
    species: 'DOG',
    breed: '',
    sex: '',
    birthDate: '',
    deathDate: '',
    epitaph: '',
  };
}

function emptyMediaForm(): MediaForm {
  return {
    mediaType: 'IMAGE',
    originalFilename: '',
    contentType: 'image/jpeg',
    byteSize: '0',
  };
}

function emptyEntryForm(): EntryForm {
  return {
    entryType: 'NOTE',
    title: '',
    body: '',
    occurredOn: '',
    mediaId: '',
  };
}

createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>);
