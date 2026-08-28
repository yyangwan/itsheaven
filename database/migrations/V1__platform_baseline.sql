CREATE TABLE app_user (
    id                    uuid PRIMARY KEY,
    status                varchar(24) NOT NULL CHECK (status IN ('ACTIVE','FROZEN','CANCELLED')),
    wechat_openid_hash    bytea,
    wechat_unionid_hash   bytea,
    wechat_session_key_ciphertext bytea,
    display_name_ciphertext bytea,
    phone_ciphertext      bytea,
    phone_lookup_hash     bytea,
    token_version         integer NOT NULL DEFAULT 0,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uq_app_user_wechat_openid_hash
    ON app_user(wechat_openid_hash) WHERE wechat_openid_hash IS NOT NULL;
CREATE INDEX idx_app_user_wechat_unionid_hash
    ON app_user(wechat_unionid_hash) WHERE wechat_unionid_hash IS NOT NULL;
CREATE UNIQUE INDEX uq_app_user_phone_hash
    ON app_user(phone_lookup_hash) WHERE phone_lookup_hash IS NOT NULL;

CREATE TABLE organization (
    id                    uuid PRIMARY KEY,
    name                  varchar(120) NOT NULL,
    status                varchar(24) NOT NULL CHECK (status IN ('ACTIVE','FROZEN','CANCELLED')),
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);

CREATE TABLE org_store (
    id                    uuid PRIMARY KEY,
    organization_id       uuid NOT NULL REFERENCES organization(id),
    name                  varchar(120) NOT NULL,
    status                varchar(24) NOT NULL CHECK (status IN ('ACTIVE','FROZEN','CLOSED')),
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_org_store_org ON org_store(organization_id, created_at DESC);

CREATE TABLE org_staff (
    id                    uuid PRIMARY KEY,
    organization_id       uuid NOT NULL REFERENCES organization(id),
    store_id              uuid REFERENCES org_store(id),
    username              varchar(80) NOT NULL UNIQUE,
    display_name          varchar(120) NOT NULL,
    password_hash         varchar(256) NOT NULL,
    roles                 varchar(512) NOT NULL,
    require_totp          boolean NOT NULL DEFAULT false,
    totp_secret_ciphertext bytea,
    totp_confirmed_at     timestamptz,
    status                varchar(24) NOT NULL CHECK (status IN ('ACTIVE','FROZEN','LEFT')),
    token_version         integer NOT NULL DEFAULT 0,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_org_staff_org ON org_staff(organization_id, created_at DESC);

CREATE TABLE user_session (
    id                    uuid PRIMARY KEY,
    actor_type            varchar(24) NOT NULL CHECK (actor_type IN ('USER','STAFF')),
    actor_id              uuid NOT NULL,
    refresh_token_hash    bytea NOT NULL UNIQUE,
    refresh_family_id     uuid NOT NULL,
    user_agent_hash       bytea,
    ip_hash               bytea,
    issued_at             timestamptz NOT NULL,
    access_expires_at     timestamptz NOT NULL,
    refresh_expires_at    timestamptz NOT NULL,
    privileged_until      timestamptz,
    rotated_from_session_id uuid REFERENCES user_session(id),
    revoked_at            timestamptz,
    revoke_reason         varchar(64),
    created_at            timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_user_session_actor ON user_session(actor_type, actor_id, issued_at DESC);
CREATE INDEX idx_user_session_refresh_expiry ON user_session(refresh_expires_at)
    WHERE revoked_at IS NULL;

CREATE TABLE memorial (
    id                    uuid PRIMARY KEY,
    owner_id              uuid REFERENCES app_user(id),
    source_type           varchar(16) NOT NULL CHECK (source_type IN ('SELF','ORG')),
    source_store_id       uuid,
    source_invite_id      uuid UNIQUE,
    status                varchar(24) NOT NULL CHECK
        (status IN ('DRAFT','ACTIVE','READ_ONLY','RESTRICTED','DELETION_PENDING','DELETED')),
    privacy_level         varchar(16) NOT NULL DEFAULT 'PRIVATE' CHECK
        (privacy_level IN ('PRIVATE','LINK')),
    plan_type             varchar(24) NOT NULL DEFAULT 'FREE' CHECK
        (plan_type IN ('FREE','DIGITAL','NFC_CARD','NFC_FRAME')),
    paid_started_at       timestamptz,
    retention_until       timestamptz NOT NULL,
    read_only_at          timestamptz,
    deletion_effective_at timestamptz,
    image_count           integer NOT NULL DEFAULT 0 CHECK (image_count >= 0),
    video_count           integer NOT NULL DEFAULT 0 CHECK (video_count >= 0),
    storage_bytes         bigint NOT NULL DEFAULT 0 CHECK (storage_bytes >= 0),
    reserved_bytes        bigint NOT NULL DEFAULT 0 CHECK (reserved_bytes >= 0),
    link_version          integer NOT NULL DEFAULT 0,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_memorial_owner_updated ON memorial(owner_id, updated_at DESC);
CREATE INDEX idx_memorial_retention ON memorial(retention_until)
    WHERE status IN ('ACTIVE','READ_ONLY');
CREATE INDEX idx_memorial_store_source ON memorial(source_store_id, created_at DESC)
    WHERE source_type = 'ORG';

CREATE TABLE memorial_invite (
    id                    uuid PRIMARY KEY,
    organization_id       uuid NOT NULL REFERENCES organization(id),
    store_id              uuid REFERENCES org_store(id),
    memorial_id           uuid NOT NULL UNIQUE REFERENCES memorial(id),
    created_by_staff_id   uuid NOT NULL REFERENCES org_staff(id),
    claim_token_hash      bytea NOT NULL UNIQUE,
    status                varchar(24) NOT NULL CHECK
        (status IN ('ACTIVE','CLAIMED','EXPIRED','CANCELLED')),
    expires_at            timestamptz NOT NULL,
    claimed_by_user_id    uuid REFERENCES app_user(id),
    claimed_at            timestamptz,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_memorial_invite_org ON memorial_invite(organization_id, created_at DESC);
CREATE INDEX idx_memorial_invite_store ON memorial_invite(store_id, created_at DESC)
    WHERE store_id IS NOT NULL;
CREATE INDEX idx_memorial_invite_active_expiry ON memorial_invite(expires_at)
    WHERE status = 'ACTIVE';

CREATE TABLE pet_profile (
    memorial_id        uuid PRIMARY KEY REFERENCES memorial(id),
    name_ciphertext    bytea NOT NULL,
    species            varchar(40) NOT NULL,
    breed_ciphertext   bytea,
    sex                 varchar(16),
    birth_value         date,
    birth_precision     varchar(8) CHECK (birth_precision IN ('DAY','MONTH','YEAR')),
    death_value         date,
    death_precision     varchar(8) CHECK (death_precision IN ('DAY','MONTH','YEAR')),
    epitaph_ciphertext bytea,
    cover_media_id      uuid,
    updated_at          timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE media_asset (
    id                    uuid PRIMARY KEY,
    memorial_id           uuid NOT NULL REFERENCES memorial(id),
    owner_id              uuid NOT NULL REFERENCES app_user(id),
    media_type            varchar(16) NOT NULL CHECK (media_type IN ('IMAGE','VIDEO')),
    object_key            varchar(512) NOT NULL,
    original_filename_ciphertext bytea,
    content_type          varchar(120) NOT NULL,
    byte_size             bigint NOT NULL CHECK (byte_size >= 0),
    width                 integer CHECK (width IS NULL OR width > 0),
    height                integer CHECK (height IS NULL OR height > 0),
    duration_seconds      integer CHECK (duration_seconds IS NULL OR duration_seconds >= 0),
    status                varchar(24) NOT NULL CHECK
        (status IN ('UPLOADED','PROCESSING','READY','REJECTED','DELETED')),
    moderation_status     varchar(24) NOT NULL DEFAULT 'PENDING' CHECK
        (moderation_status IN ('PENDING','PASSED','REJECTED')),
    moderation_risk_level varchar(8) CHECK
        (moderation_risk_level IS NULL OR moderation_risk_level IN ('L0','L1','L2','L3','C1')),
    moderation_source     varchar(32),
    rejection_reason_ciphertext bytea,
    moderated_at          timestamptz,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_media_asset_memorial ON media_asset(memorial_id, created_at DESC)
    WHERE status <> 'DELETED';

CREATE TABLE media_moderation_event (
    id                    uuid PRIMARY KEY,
    media_id              uuid NOT NULL REFERENCES media_asset(id),
    actor_id              uuid,
    source                varchar(32) NOT NULL,
    decision              varchar(24) NOT NULL CHECK (decision IN ('PASSED','REJECTED')),
    risk_level            varchar(8) NOT NULL CHECK (risk_level IN ('L0','L1','L2','L3','C1')),
    reason_ciphertext     bytea,
    rule_version          varchar(64),
    provider_result_digest varchar(128),
    created_at            timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_media_moderation_event_media ON media_moderation_event(media_id, created_at DESC);

CREATE TABLE media_upload_intent (
    id                    uuid PRIMARY KEY,
    memorial_id           uuid NOT NULL REFERENCES memorial(id),
    owner_id              uuid NOT NULL REFERENCES app_user(id),
    media_type            varchar(16) NOT NULL CHECK (media_type IN ('IMAGE','VIDEO')),
    object_key            varchar(512) NOT NULL UNIQUE,
    original_filename_ciphertext bytea,
    content_type          varchar(120) NOT NULL,
    byte_size             bigint NOT NULL CHECK (byte_size >= 0),
    width                 integer CHECK (width IS NULL OR width > 0),
    height                integer CHECK (height IS NULL OR height > 0),
    duration_seconds      integer CHECK (duration_seconds IS NULL OR duration_seconds >= 0),
    storage_provider      varchar(32) NOT NULL,
    status                varchar(24) NOT NULL CHECK
        (status IN ('CREATED','COMPLETED','EXPIRED','CANCELLED')),
    expires_at            timestamptz NOT NULL,
    completed_media_id    uuid REFERENCES media_asset(id),
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_media_upload_intent_owner ON media_upload_intent(owner_id, created_at DESC);
CREATE INDEX idx_media_upload_intent_expiry ON media_upload_intent(expires_at)
    WHERE status = 'CREATED';

ALTER TABLE pet_profile
    ADD CONSTRAINT fk_pet_profile_cover_media
    FOREIGN KEY (cover_media_id) REFERENCES media_asset(id);

CREATE TABLE memorial_entry (
    id                    uuid PRIMARY KEY,
    memorial_id           uuid NOT NULL REFERENCES memorial(id),
    owner_id              uuid NOT NULL REFERENCES app_user(id),
    entry_type            varchar(24) NOT NULL CHECK (entry_type IN ('NOTE','MILESTONE')),
    title_ciphertext      bytea,
    body_ciphertext       bytea NOT NULL,
    occurred_on           date,
    status                varchar(24) NOT NULL CHECK
        (status IN ('DRAFT','PUBLISHED','HIDDEN','DELETED')),
    moderation_status     varchar(24) NOT NULL DEFAULT 'PENDING' CHECK
        (moderation_status IN ('PENDING','PASSED','REJECTED')),
    moderation_risk_level varchar(8) CHECK
        (moderation_risk_level IS NULL OR moderation_risk_level IN ('L0','L1','L2','L3','C1')),
    rejection_reason_ciphertext bytea,
    moderated_at          timestamptz,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_memorial_entry_memorial ON memorial_entry(memorial_id, created_at DESC)
    WHERE status <> 'DELETED';

CREATE TABLE memorial_entry_media (
    entry_id              uuid NOT NULL REFERENCES memorial_entry(id) ON DELETE CASCADE,
    media_id              uuid NOT NULL REFERENCES media_asset(id),
    sort_order            integer NOT NULL DEFAULT 0,
    PRIMARY KEY (entry_id, media_id)
);

CREATE TABLE share_link (
    id                    uuid PRIMARY KEY,
    memorial_id           uuid NOT NULL REFERENCES memorial(id),
    token_hash            bytea NOT NULL UNIQUE,
    scope                 varchar(24) NOT NULL CHECK
        (scope IN ('VIEW_ONLY','VIEW_COMMENT','VIEW_SELECTED','NFC_VIEW')),
    selected_ids          jsonb,
    expires_at            timestamptz,
    revoked_at            timestamptz,
    created_by            uuid NOT NULL REFERENCES app_user(id),
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_share_link_memorial_active ON share_link(memorial_id, created_at DESC)
    WHERE revoked_at IS NULL;
CREATE INDEX idx_share_link_expiry ON share_link(expires_at)
    WHERE revoked_at IS NULL AND expires_at IS NOT NULL;

CREATE TABLE guest_session (
    id                    uuid PRIMARY KEY,
    share_link_id         uuid NOT NULL REFERENCES share_link(id),
    memorial_id           uuid NOT NULL REFERENCES memorial(id),
    token_hash            bytea NOT NULL UNIQUE,
    ip_hash               bytea NOT NULL,
    user_agent_hash       bytea,
    expires_at            timestamptz NOT NULL,
    revoked_at            timestamptz,
    last_seen_at          timestamptz NOT NULL DEFAULT now(),
    created_at            timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_guest_session_share_ip ON guest_session(share_link_id, ip_hash, created_at DESC);
CREATE INDEX idx_guest_session_expiry ON guest_session(expires_at) WHERE revoked_at IS NULL;

CREATE TABLE visitor_candle (
    id                    uuid PRIMARY KEY,
    memorial_id           uuid NOT NULL REFERENCES memorial(id),
    share_link_id         uuid NOT NULL REFERENCES share_link(id),
    guest_session_id      uuid NOT NULL REFERENCES guest_session(id),
    offered_on            date NOT NULL,
    created_at            timestamptz NOT NULL DEFAULT now(),
    UNIQUE (memorial_id, guest_session_id, offered_on)
);
CREATE INDEX idx_visitor_candle_memorial ON visitor_candle(memorial_id, created_at DESC);

CREATE TABLE visitor_message (
    id                    uuid PRIMARY KEY,
    memorial_id           uuid NOT NULL REFERENCES memorial(id),
    share_link_id         uuid NOT NULL REFERENCES share_link(id),
    guest_session_id      uuid NOT NULL REFERENCES guest_session(id),
    nickname_ciphertext   bytea,
    body_ciphertext       bytea NOT NULL,
    status                varchar(24) NOT NULL DEFAULT 'PENDING' CHECK
        (status IN ('PENDING','PASSED','REJECTED','DELETED')),
    moderation_risk_level varchar(8) CHECK
        (moderation_risk_level IS NULL OR moderation_risk_level IN ('L0','L1','L2','L3','C1')),
    rejection_reason_ciphertext bytea,
    moderated_at          timestamptz,
    report_count          integer NOT NULL DEFAULT 0 CHECK (report_count >= 0),
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer NOT NULL DEFAULT 0
);
CREATE INDEX idx_visitor_message_public ON visitor_message(memorial_id, created_at DESC)
    WHERE status = 'PASSED';
CREATE INDEX idx_visitor_message_pending ON visitor_message(created_at)
    WHERE status = 'PENDING';

CREATE TABLE visitor_message_moderation_event (
    id                    uuid PRIMARY KEY,
    message_id            uuid NOT NULL REFERENCES visitor_message(id),
    actor_id              uuid,
    source                varchar(32) NOT NULL,
    decision              varchar(24) NOT NULL CHECK (decision IN ('PASSED','REJECTED','DELETED')),
    risk_level            varchar(8) CHECK
        (risk_level IS NULL OR risk_level IN ('L0','L1','L2','L3','C1')),
    reason_ciphertext     bytea,
    rule_version          varchar(64),
    created_at            timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_visitor_message_moderation_event_message
    ON visitor_message_moderation_event(message_id, created_at DESC);

CREATE TABLE visitor_message_report (
    id                    uuid PRIMARY KEY,
    message_id            uuid NOT NULL REFERENCES visitor_message(id),
    guest_session_id      uuid NOT NULL REFERENCES guest_session(id),
    reason_ciphertext     bytea,
    created_at            timestamptz NOT NULL DEFAULT now(),
    UNIQUE (message_id, guest_session_id)
);
CREATE INDEX idx_visitor_message_report_message ON visitor_message_report(message_id, created_at DESC);

CREATE TABLE idempotency_record (
    idempotency_key    varchar(128) PRIMARY KEY,
    actor_id           uuid NOT NULL,
    operation          varchar(128) NOT NULL,
    request_hash       bytea NOT NULL,
    target_id          uuid,
    response_status    integer,
    response_body      jsonb,
    expires_at         timestamptz NOT NULL,
    created_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_idempotency_expiry ON idempotency_record(expires_at);

CREATE TABLE audit_event (
    id                 uuid PRIMARY KEY,
    request_id         varchar(128) NOT NULL,
    actor_type         varchar(24) NOT NULL,
    actor_id           uuid,
    action             varchar(128) NOT NULL,
    target_type        varchar(64) NOT NULL,
    target_id          varchar(128),
    result             varchar(24) NOT NULL,
    metadata           jsonb NOT NULL DEFAULT '{}'::jsonb,
    occurred_at        timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_audit_target ON audit_event(target_type, target_id, occurred_at DESC);
CREATE INDEX idx_audit_actor ON audit_event(actor_id, occurred_at DESC);

CREATE TABLE outbox_event (
    id                 uuid PRIMARY KEY,
    aggregate_type     varchar(64) NOT NULL,
    aggregate_id       varchar(128) NOT NULL,
    event_type         varchar(128) NOT NULL,
    payload             jsonb NOT NULL,
    occurred_at        timestamptz NOT NULL,
    published_at       timestamptz,
    attempts           integer NOT NULL DEFAULT 0,
    last_error_code    varchar(128)
);
CREATE INDEX idx_outbox_unpublished ON outbox_event(occurred_at)
    WHERE published_at IS NULL;

CREATE TABLE async_task (
    id                 uuid PRIMARY KEY,
    task_type          varchar(128) NOT NULL,
    idempotency_key    varchar(256) NOT NULL UNIQUE,
    payload             jsonb NOT NULL,
    status              varchar(24) NOT NULL CHECK
        (status IN ('PENDING','RUNNING','SUCCEEDED','RETRY_WAIT','DEAD')),
    run_after           timestamptz NOT NULL DEFAULT now(),
    attempts            integer NOT NULL DEFAULT 0,
    max_attempts        integer NOT NULL DEFAULT 8,
    locked_by           varchar(128),
    locked_until        timestamptz,
    last_error_code     varchar(128),
    last_error_message  varchar(512),
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_async_task_ready ON async_task(run_after, created_at)
    WHERE status IN ('PENDING','RETRY_WAIT');
