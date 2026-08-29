import { PUBLIC_WEB_BASE_URL } from '../../config';
import { ApiError, ensureWechatPrivacyAuthorization, getRememberedMemorialId, putFile, rememberMemorialId, request } from '../../utils/api';
import type { MediaAsset, MediaUploadIntent, Memorial, MemorialEntry, OwnerVisitorMessage, ShareLink } from '../../utils/types';

type Envelope<T> = { data: T };
type DisplayMediaAsset = MediaAsset & { displayName: string; typeLabel: string; statusLabel: string; moderationLabel: string };
type DisplayMemorialEntry = MemorialEntry & { moderationLabel: string };
type DisplayShareLink = ShareLink & { scopeLabel: string; statusLabel: string };
type DisplayVisitorMessage = OwnerVisitorMessage & { statusLabel: string };

function fileContentType(path: string, mediaType: string): string {
  const extension = path.split('.').pop()?.toLowerCase();
  if (mediaType === 'VIDEO') return extension === 'mov' ? 'video/quicktime' : 'video/mp4';
  if (extension === 'png') return 'image/png';
  if (extension === 'webp') return 'image/webp';
  return 'image/jpeg';
}

function confirm(content: string): Promise<boolean> {
  return new Promise((resolve) => wx.showModal({ title: '请确认', content, confirmColor: '#8a6552', success: (result: any) => resolve(result.confirm), fail: () => resolve(false) }));
}

function moderationLabel(status: string): string {
  return { PENDING: '检查中', PASSED: '已展示', REJECTED: '暂未展示' }[status] || '处理中';
}

function mediaStatusLabel(status: string): string {
  return { UPLOADED: '已保存', READY: '已保存', REJECTED: '暂未展示', FAILED: '上传失败', DELETED: '已删除' }[status] || '处理中';
}

function shareStatusLabel(status: string): string {
  return { ACTIVE: '可访问', REVOKED: '已停止', EXPIRED: '已到期' }[status] || '不可访问';
}

function visitorStatusLabel(status: string): string {
  return { PENDING: '检查中', PASSED: '已展示', REJECTED: '暂未展示' }[status] || '处理中';
}

function displayMedia(items: MediaAsset[]): DisplayMediaAsset[] {
  return items.map((item, index) => ({
    ...item,
    displayName: `${item.media_type === 'IMAGE' ? '照片' : '视频'} ${index + 1}`,
    typeLabel: item.media_type === 'IMAGE' ? '照片' : '视频',
    statusLabel: mediaStatusLabel(item.status),
    moderationLabel: moderationLabel(item.moderation_status),
  }));
}

function displayEntries(items: MemorialEntry[]): DisplayMemorialEntry[] {
  return items.map((item) => ({ ...item, moderationLabel: moderationLabel(item.moderation_status) }));
}

function displayShares(items: ShareLink[]): DisplayShareLink[] {
  return items.map((item) => ({
    ...item,
    scopeLabel: item.scope === 'VIEW_COMMENT' ? '可查看并留下心意' : '仅查看',
    statusLabel: shareStatusLabel(item.status),
  }));
}

function displayMessages(items: OwnerVisitorMessage[]): DisplayVisitorMessage[] {
  return items.map((item) => ({ ...item, statusLabel: visitorStatusLabel(item.status) }));
}

Page({
  data: {
    memorialId: '',
    memorial: null as Memorial | null,
    busy: false,
    message: '正在读取纪念空间…',
    tabs: [
      { key: 'profile', label: '资料' }, { key: 'timeline', label: '时间线' },
      { key: 'media', label: '相册' }, { key: 'share', label: '分享' }, { key: 'messages', label: '留言' },
    ],
    activeTab: 'profile',
    speciesOptions: ['狗狗', '猫咪', '兔兔', '其他'],
    speciesValues: ['DOG', 'CAT', 'RABBIT', 'OTHER'],
    sexOptions: ['暂不填写', '男孩', '女孩', '不确定'],
    sexValues: ['', 'MALE', 'FEMALE', 'UNKNOWN'],
    speciesIndex: 0,
    sexIndex: 0,
    profile: { name: '', breed: '', birthDate: '', deathDate: '', epitaph: '' },
    mediaList: [] as DisplayMediaAsset[],
    selectedMedia: null as null | { path: string; mediaType: 'IMAGE' | 'VIDEO'; filename: string; contentType: string; byteSize: number },
    entries: [] as DisplayMemorialEntry[],
    editingEntryId: '',
    entryTypeOptions: ['想念札记', '生命节点'],
    entryTypeValues: ['NOTE', 'MILESTONE'],
    entryTypeIndex: 0,
    entryForm: { title: '', body: '', occurredOn: '', mediaId: '' },
    shareScopeOptions: ['仅查看', '查看、点烛与留言'],
    shareScopeValues: ['VIEW_ONLY', 'VIEW_COMMENT'],
    shareScopeIndex: 1,
    shareExpirationOptions: ['24小时', '7天', '30天', '长期有效'],
    shareExpirationValues: ['24H', '7D', '30D', 'PERMANENT'],
    shareExpirationIndex: 1,
    shareLinks: [] as DisplayShareLink[],
    lastShareUrl: '',
    visitorMessages: [] as DisplayVisitorMessage[],
  },

  onLoad(options: Record<string, string>) {
    const memorialId = options.id || getRememberedMemorialId();
    if (!memorialId) {
      this.setData({ message: '未找到纪念空间，请返回首页重新进入。' });
      return;
    }
    rememberMemorialId(memorialId);
    this.setData({ memorialId });
    this.loadAll();
  },

  async onPullDownRefresh() {
    await this.loadAll();
    wx.stopPullDownRefresh();
  },

  switchTab(event: any) { this.setData({ activeTab: event.currentTarget.dataset.key }); },

  async loadAll() {
    if (!this.data.memorialId) return;
    this.setData({ busy: true });
    try {
      const id = this.data.memorialId;
      const [memorial, media, entries, links, messages] = await Promise.all([
        request<Envelope<Memorial>>(`/api/v1/memorials/${id}`, { auth: true }),
        request<Envelope<MediaAsset[]>>(`/api/v1/memorials/${id}/media`, { auth: true }),
        request<Envelope<MemorialEntry[]>>(`/api/v1/memorials/${id}/entries`, { auth: true }),
        request<Envelope<ShareLink[]>>(`/api/v1/memorials/${id}/share-links`, { auth: true }),
        request<Envelope<OwnerVisitorMessage[]>>(`/api/v1/memorials/${id}/visitor-messages`, { auth: true }),
      ]);
      this.applyMemorial(memorial.data);
      this.setData({
        mediaList: displayMedia(media.data), entries: displayEntries(entries.data),
        shareLinks: displayShares(links.data), visitorMessages: displayMessages(messages.data),
        message: '已经更新到最新内容。',
      });
    } catch (error) { this.showError(error, '读取纪念空间失败'); }
    finally { this.setData({ busy: false }); }
  },

  applyMemorial(memorial: Memorial) {
    const speciesIndex = Math.max(0, this.data.speciesValues.indexOf(memorial.pet.species));
    const sexIndex = Math.max(0, this.data.sexValues.indexOf(memorial.pet.sex || ''));
    this.setData({
      memorial, speciesIndex, sexIndex,
      profile: {
        name: memorial.pet.name || '', breed: memorial.pet.breed || '', birthDate: memorial.pet.birth_date || '',
        deathDate: memorial.pet.death_date || '', epitaph: memorial.pet.epitaph || '',
      },
    });
    wx.setNavigationBarTitle({ title: `${memorial.pet.name} · 宠它一生` });
  },

  onProfileInput(event: any) { this.setData({ [`profile.${event.currentTarget.dataset.field}`]: event.detail.value }); },
  onSpeciesChange(event: any) { this.setData({ speciesIndex: Number(event.detail.value) }); },
  onSexChange(event: any) { this.setData({ sexIndex: Number(event.detail.value) }); },

  async saveProfile() {
    if (!this.data.profile.name.trim()) return this.setData({ message: '宠物名字不能为空。' });
    this.setData({ busy: true, message: '正在保存资料…' });
    try {
      const response = await request<Envelope<Memorial>>(`/api/v1/memorials/${this.data.memorialId}`, {
        method: 'PATCH', auth: true, data: {
          name: this.data.profile.name.trim(), species: this.data.speciesValues[this.data.speciesIndex],
          breed: this.data.profile.breed.trim() || null, sex: this.data.sexValues[this.data.sexIndex] || null,
          birth_date: this.data.profile.birthDate || null, death_date: this.data.profile.deathDate || null,
          epitaph: this.data.profile.epitaph.trim() || null,
        },
      });
      this.applyMemorial(response.data);
      this.setData({ message: '资料已保存。' });
    } catch (error) { this.showError(error, '保存失败'); }
    finally { this.setData({ busy: false }); }
  },

  async chooseMedia() {
    try {
      await ensureWechatPrivacyAuthorization();
    } catch {
      this.setData({ message: '需要同意小程序隐私保护指引后才能选择照片或视频。' });
      return;
    }
    wx.chooseMedia({
      count: 1, mediaType: ['image', 'video'], sourceType: ['album', 'camera'],
      success: (result: any) => {
        const file = result.tempFiles[0];
        const mediaType = file.fileType === 'video' ? 'VIDEO' : 'IMAGE';
        const filename = file.tempFilePath.split('/').pop() || `memory-${Date.now()}`;
        this.setData({ selectedMedia: { path: file.tempFilePath, mediaType, filename, contentType: fileContentType(file.tempFilePath, mediaType), byteSize: file.size || 0 }, message: '已选择，确认后会保存到纪念空间。' });
      },
      fail: (error: any) => { if (!String(error.errMsg || '').includes('cancel')) this.setData({ message: '选择文件失败，请检查相册权限。' }); },
    });
  },

  async uploadMedia() {
    const selected = this.data.selectedMedia;
    if (!selected) return this.setData({ message: '请先选择一张照片或一段视频。' });
    this.setData({ busy: true, message: '正在上传…' });
    try {
      const prepared = await request<Envelope<MediaUploadIntent>>(`/api/v1/memorials/${this.data.memorialId}/media/upload-intents`, {
        method: 'POST', auth: true, data: {
          media_type: selected.mediaType, original_filename: selected.filename,
          content_type: selected.contentType, byte_size: selected.byteSize,
        },
      });
      await putFile(prepared.data.upload_url, prepared.data.upload_headers, selected.path);
      await request(`/api/v1/memorials/${this.data.memorialId}/media/upload-intents/${prepared.data.id}/complete`, {
        method: 'POST', auth: true, data: { completion_proof: prepared.data.completion_proof },
      });
      this.setData({ selectedMedia: null, message: '已保存，检查完成后可分享给亲友。' });
      await this.loadAll();
    } catch (error) { this.showError(error, '媒体上传失败'); }
    finally { this.setData({ busy: false }); }
  },

  async setCover(event: any) {
    this.setData({ busy: true });
    try {
      await request(`/api/v1/memorials/${this.data.memorialId}/media/${event.currentTarget.dataset.id}/cover`, { method: 'PUT', auth: true });
      await this.loadAll();
      this.setData({ message: '封面已更新。' });
    } catch (error) { this.showError(error, '设置封面失败'); }
    finally { this.setData({ busy: false }); }
  },

  async deleteMedia(event: any) {
    if (!await confirm('删除后，相关回忆中也不会再显示这张照片或视频。确认删除吗？')) return;
    this.setData({ busy: true });
    try {
      await request(`/api/v1/memorials/${this.data.memorialId}/media/${event.currentTarget.dataset.id}`, { method: 'DELETE', auth: true });
      await this.loadAll();
      this.setData({ message: '照片或视频已删除。' });
    } catch (error) { this.showError(error, '删除媒体失败'); }
    finally { this.setData({ busy: false }); }
  },

  onEntryInput(event: any) { this.setData({ [`entryForm.${event.currentTarget.dataset.field}`]: event.detail.value }); },
  onEntryTypeChange(event: any) { this.setData({ entryTypeIndex: Number(event.detail.value) }); },
  onEntryMediaChange(event: any) {
    const media = this.data.mediaList[Number(event.detail.value)];
    this.setData({ 'entryForm.mediaId': media?.id || '' });
  },

  editEntry(event: any) {
    const entry = this.data.entries.find((item: MemorialEntry) => item.id === event.currentTarget.dataset.id);
    if (!entry) return;
    this.setData({ activeTab: 'timeline', editingEntryId: entry.id, entryTypeIndex: entry.entry_type === 'MILESTONE' ? 1 : 0,
      entryForm: { title: entry.title || '', body: entry.body, occurredOn: entry.occurred_on || '', mediaId: entry.media[0]?.id || '' }, message: '已载入这条回忆，保存后会重新审核。' });
  },

  cancelEntryEdit() { this.setData({ editingEntryId: '', entryTypeIndex: 0, entryForm: { title: '', body: '', occurredOn: '', mediaId: '' } }); },

  async saveEntry() {
    if (!this.data.entryForm.body.trim()) return this.setData({ message: '请先写下想保存的回忆。' });
    const editing = this.data.editingEntryId;
    const path = editing ? `/api/v1/memorials/${this.data.memorialId}/entries/${editing}` : `/api/v1/memorials/${this.data.memorialId}/entries`;
    this.setData({ busy: true, message: editing ? '正在保存修改…' : '正在发布回忆…' });
    try {
      await request(path, { method: editing ? 'PATCH' : 'POST', auth: true, data: {
        entry_type: this.data.entryTypeValues[this.data.entryTypeIndex], title: this.data.entryForm.title.trim() || null,
        body: this.data.entryForm.body.trim(), occurred_on: this.data.entryForm.occurredOn || null,
        media_ids: this.data.entryForm.mediaId ? [this.data.entryForm.mediaId] : [],
      } });
      this.cancelEntryEdit();
      await this.loadAll();
      this.setData({ message: editing ? '回忆已更新，正在重新审核。' : '回忆已发布，审核通过后可在分享页显示。' });
    } catch (error) { this.showError(error, '保存回忆失败'); }
    finally { this.setData({ busy: false }); }
  },

  async deleteEntry(event: any) {
    if (!await confirm('确认删除这条回忆吗？')) return;
    this.setData({ busy: true });
    try {
      await request(`/api/v1/memorials/${this.data.memorialId}/entries/${event.currentTarget.dataset.id}`, { method: 'DELETE', auth: true });
      await this.loadAll();
      this.setData({ message: '回忆已删除。' });
    } catch (error) { this.showError(error, '删除回忆失败'); }
    finally { this.setData({ busy: false }); }
  },

  onShareScopeChange(event: any) { this.setData({ shareScopeIndex: Number(event.detail.value) }); },
  onShareExpirationChange(event: any) { this.setData({ shareExpirationIndex: Number(event.detail.value) }); },

  async createShareLink() {
    this.setData({ busy: true, lastShareUrl: '', message: '正在生成分享链接…' });
    try {
      const response = await request<Envelope<ShareLink & { token: string; path: string }>>(`/api/v1/memorials/${this.data.memorialId}/share-links`, {
        method: 'POST', auth: true, data: {
          scope: this.data.shareScopeValues[this.data.shareScopeIndex], expiration: this.data.shareExpirationValues[this.data.shareExpirationIndex],
        },
      });
      this.setData({ lastShareUrl: `${PUBLIC_WEB_BASE_URL}${response.data.path}`, message: '分享链接已生成，请现在复制保存。' });
      await this.loadLinks();
    } catch (error) { this.showError(error, '创建分享链接失败'); }
    finally { this.setData({ busy: false }); }
  },

  copyShareLink() {
    if (this.data.lastShareUrl) wx.setClipboardData({ data: this.data.lastShareUrl, success: () => this.setData({ message: '分享链接已复制。' }) });
  },

  async loadLinks() {
    const response = await request<Envelope<ShareLink[]>>(`/api/v1/memorials/${this.data.memorialId}/share-links`, { auth: true });
    this.setData({ shareLinks: displayShares(response.data) });
  },

  async revokeShareLink(event: any) {
    if (!await confirm('撤销后旧链接会立即失效，确认撤销吗？')) return;
    this.setData({ busy: true });
    try {
      await request(`/api/v1/memorials/${this.data.memorialId}/share-links/${event.currentTarget.dataset.id}`, { method: 'DELETE', auth: true });
      await this.loadLinks();
      this.setData({ lastShareUrl: '', message: '旧分享入口已立即失效。' });
    } catch (error) { this.showError(error, '撤销失败'); }
    finally { this.setData({ busy: false }); }
  },

  async deleteVisitorMessage(event: any) {
    if (!await confirm('删除后公开页将立即不再显示这条留言。')) return;
    this.setData({ busy: true });
    try {
      await request(`/api/v1/memorials/${this.data.memorialId}/visitor-messages/${event.currentTarget.dataset.id}`, { method: 'DELETE', auth: true });
      const response = await request<Envelope<OwnerVisitorMessage[]>>(`/api/v1/memorials/${this.data.memorialId}/visitor-messages`, { auth: true });
      this.setData({ visitorMessages: displayMessages(response.data), message: '留言已删除。' });
    } catch (error) { this.showError(error, '删除留言失败'); }
    finally { this.setData({ busy: false }); }
  },

  showError(error: unknown, fallback: string) {
    const message = error instanceof ApiError ? error.message : error instanceof Error ? error.message : fallback;
    this.setData({ message });
    if (error instanceof ApiError && error.status === 401) setTimeout(() => wx.reLaunch({ url: '/pages/index/index' }), 800);
  },
});
