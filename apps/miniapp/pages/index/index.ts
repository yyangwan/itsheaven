import { ApiError, getRememberedMemorialId, isLoggedIn, loginWithWechat, logout, rememberMemorialId, request } from '../../utils/api';
import type { Memorial } from '../../utils/types';

type ClaimResponse = { data: { memorial: Memorial } };
type MemorialResponse = { data: Memorial };
type MemorialListResponse = { data: Memorial[] };

Page({
  data: {
    busy: false,
    loggedIn: false,
    privacyAccepted: false,
    nickname: '',
    claimToken: '',
    createName: '',
    speciesOptions: ['狗狗', '猫咪', '兔兔', '其他'],
    speciesValues: ['DOG', 'CAT', 'RABBIT', 'OTHER'],
    speciesIndex: 0,
    message: '登录后，就可以开始为它保存回忆。',
    rememberedMemorialId: '',
    memorials: [] as Memorial[],
  },

  onLoad(options: Record<string, string>) {
    let token = options.token || options.claim_token || options.scene || '';
    try { token = decodeURIComponent(token); } catch { /* keep original */ }
    this.setData({ claimToken: token, message: token ? '已识别邀请信息，登录后即可继续。' : this.data.message });
  },

  onShow() {
    this.setData({ loggedIn: isLoggedIn(), rememberedMemorialId: getRememberedMemorialId() });
    if (isLoggedIn()) this.loadOwnedMemorials();
  },

  onPrivacyChange(event: any) {
    this.setData({ privacyAccepted: event.detail.value.includes('accepted') });
  },

  onNicknameInput(event: any) { this.setData({ nickname: event.detail.value }); },
  onClaimTokenInput(event: any) { this.setData({ claimToken: event.detail.value.trim() }); },
  onCreateNameInput(event: any) { this.setData({ createName: event.detail.value }); },
  onSpeciesChange(event: any) { this.setData({ speciesIndex: Number(event.detail.value) }); },

  async login() {
    if (!this.data.privacyAccepted) return this.setData({ message: '请先了解并同意信息收集与使用说明。' });
    this.setData({ busy: true, message: '正在登录…' });
    try {
      await loginWithWechat(this.data.nickname);
      this.setData({ loggedIn: true, message: '已登录，可以开始创建或继续整理。' });
      await this.loadOwnedMemorials();
    } catch (error) { this.showError(error, '登录失败，请稍后重试'); }
    finally { this.setData({ busy: false }); }
  },

  async ensureLogin(): Promise<boolean> {
    if (isLoggedIn()) return true;
    if (!this.data.privacyAccepted) {
      this.setData({ message: '请先了解并同意信息收集与使用说明。' });
      return false;
    }
    await loginWithWechat(this.data.nickname);
    this.setData({ loggedIn: true });
    return true;
  },

  async claim() {
    if (!this.data.claimToken) return this.setData({ message: '请扫描邀请二维码，或输入邀请码。' });
    this.setData({ busy: true, message: '正在打开邀请…' });
    try {
      if (!await this.ensureLogin()) return;
      const response = await request<ClaimResponse>('/api/v1/memorial-invites/claim', {
        method: 'POST', auth: true, data: { claim_token: this.data.claimToken },
      });
      rememberMemorialId(response.data.memorial.id);
      this.setData({ rememberedMemorialId: response.data.memorial.id, message: '已进入它的纪念空间。' });
      wx.navigateTo({ url: `/pages/memorial/index?id=${response.data.memorial.id}` });
    } catch (error) { this.showError(error, '认领失败'); }
    finally { this.setData({ busy: false }); }
  },

  async createMemorial() {
    const name = this.data.createName.trim();
    if (!name) return this.setData({ message: '请先填写宠物名字。' });
    this.setData({ busy: true, message: '正在为它创建纪念空间…' });
    try {
      if (!await this.ensureLogin()) return;
      const species = this.data.speciesValues[this.data.speciesIndex];
      const response = await request<MemorialResponse>('/api/v1/memorials', {
        method: 'POST', auth: true,
        headers: { 'Idempotency-Key': `miniapp-${Date.now()}-${Math.random().toString(36).slice(2)}` },
        data: { name, species },
      });
      rememberMemorialId(response.data.id);
      this.setData({ rememberedMemorialId: response.data.id, message: '纪念空间已创建，默认仅你可见。' });
      wx.navigateTo({ url: `/pages/memorial/index?id=${response.data.id}` });
    } catch (error) { this.showError(error, '创建失败'); }
    finally { this.setData({ busy: false }); }
  },

  openMemorial() {
    if (this.data.rememberedMemorialId) wx.navigateTo({ url: `/pages/memorial/index?id=${this.data.rememberedMemorialId}` });
  },

  openOwnedMemorial(event: any) {
    const memorialId = event.currentTarget.dataset.id;
    rememberMemorialId(memorialId);
    wx.navigateTo({ url: `/pages/memorial/index?id=${memorialId}` });
  },

  async loadOwnedMemorials() {
    try {
      const response = await request<MemorialListResponse>('/api/v1/memorials', { auth: true });
      this.setData({ memorials: response.data });
      if (response.data.length) rememberMemorialId(response.data[0].id);
    } catch (error) { this.showError(error, '读取纪念空间列表失败'); }
  },

  async logout() {
    this.setData({ busy: true });
    await logout();
    this.setData({ busy: false, loggedIn: false, rememberedMemorialId: '', memorials: [], message: '已退出当前账号。' });
  },

  showError(error: unknown, fallback: string) {
    const message = error instanceof ApiError ? error.message : error instanceof Error ? error.message : fallback;
    this.setData({ message });
  },
});
