export type TokenData = {
  access_token: string;
  refresh_token: string;
  token_type: 'Bearer';
  expires_in: number;
};

export type Pet = {
  name: string;
  species: string;
  breed?: string | null;
  sex?: string | null;
  birth_date?: string | null;
  death_date?: string | null;
  epitaph?: string | null;
};

export type Memorial = {
  id: string;
  status: string;
  source_type?: string;
  privacy: string;
  plan: string;
  retention_until: string;
  version: number;
  pet: Pet;
};

export type MediaAsset = {
  id: string;
  media_type: 'IMAGE' | 'VIDEO';
  object_key: string;
  content_type: string;
  byte_size: number;
  status: string;
  moderation_status: string;
  moderation_risk_level?: string | null;
  rejection_reason?: string | null;
  cover: boolean;
  created_at: string;
};

export type MediaUploadIntent = {
  id: string;
  object_key: string;
  storage_provider: string;
  upload_url: string;
  upload_headers: Record<string, string>;
  completion_proof: string;
  expires_at: string;
  status: string;
};

export type MemorialEntry = {
  id: string;
  entry_type: 'NOTE' | 'MILESTONE';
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

export type ShareLink = {
  id: string;
  scope: 'VIEW_ONLY' | 'VIEW_COMMENT';
  expires_at?: string | null;
  revoked_at?: string | null;
  status: string;
  created_at: string;
};

export type OwnerVisitorMessage = {
  id: string;
  nickname: string;
  body: string;
  status: string;
  moderation_risk_level?: string | null;
  rejection_reason?: string | null;
  report_count: number;
  created_at: string;
};

