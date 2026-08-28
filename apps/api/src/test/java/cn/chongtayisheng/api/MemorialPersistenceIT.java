package cn.chongtayisheng.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(classes = ApiApplication.class)
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class MemorialPersistenceIT {
    private static final UUID OWNER_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID ORG_ID = UUID.fromString("018f0000-0000-7000-8000-000000000200");
    private static final UUID ADMIN_ID = UUID.fromString("018f0000-0000-7000-8000-000000000201");
    private static final UUID STORE_ID = UUID.fromString("018f0000-0000-7000-8000-000000000210");
    private static final UUID OTHER_STORE_ID = UUID.fromString("018f0000-0000-7000-8000-000000000211");
    private static final String ADMIN_PASSWORD_HASH =
            "pbkdf2_sha256$210000$aXRzaGVhdmVuLWxvY2FsIQ==$zKbXBmdZhjk7aP3GGD1ax0GGjSMy/7d5IW+C3vGIrmQ=";

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16.10-alpine")
            .withDatabaseName("itsheaven")
            .withUsername("itsheaven")
            .withPassword("test-password");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.locations", () -> "filesystem:" + migrationDirectory());
        registry.add("app.security.data-encryption-key",
                () -> "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        registry.add("app.security.token-signing-key",
                () -> "integration-test-token-signing-key-change-me-123456");
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;

    @BeforeEach
    void seedOwner() {
        jdbc.execute("""
                TRUNCATE TABLE
                    audit_event,
                    user_session,
                    idempotency_record,
                    visitor_message_report,
                    visitor_message_moderation_event,
                    visitor_message,
                    visitor_candle,
                    guest_session,
                    share_link,
                    memorial_entry_media,
                    memorial_entry,
                    media_upload_intent,
                    media_moderation_event,
                    media_asset,
                    pet_profile,
                    memorial,
                    org_staff,
                    org_store,
                    organization,
                    app_user
                CASCADE
                """);
        jdbc.update("""
                INSERT INTO app_user (id, status) VALUES (?, 'ACTIVE')
                ON CONFLICT (id) DO NOTHING
                """, OWNER_ID);
    }

    @Test
    void duplicateCreateWithSameKeyCreatesOneEncryptedRecord() throws Exception {
        var key = "create-018f0000-test";
        var body = """
                {"name":"团团","species":"CAT","death_date":"2026-08-20","epitaph":"永远想念你"}
                """;
        var accessToken = miniappAccessToken("owner-code-1");

        var first = mvc.perform(post("/api/v1/memorials")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse();
        var second = mvc.perform(post("/api/v1/memorials")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse();

        assertThat(first.getStatus()).isEqualTo(201);
        assertThat(second.getStatus()).isEqualTo(201);
        assertThat(second.getContentAsString()).contains("团团");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM memorial", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT name_ciphertext = convert_to('团团', 'UTF8') FROM pet_profile",
                Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT wechat_session_key_ciphertext = convert_to('local-session-key:owner-code-1', 'UTF8') FROM app_user WHERE wechat_openid_hash IS NOT NULL",
                Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM app_user WHERE wechat_openid_hash = convert_to('local:local-miniapp:owner-code-1', 'UTF8')",
                Integer.class)).isZero();
    }

    @Test
    void actorHeaderIsIgnoredAfterSessionAuthentication() throws Exception {
        var ownerToken = miniappAccessToken("owner-code-2");
        var otherUserToken = miniappAccessToken("owner-code-3");
        var spoofedActorId = UUID.fromString("018f0000-0000-7000-8000-000000000999");
        var created = mvc.perform(post("/api/v1/memorials")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("X-Actor-Id", spoofedActorId)
                        .header("Idempotency-Key", "create-header-ignored")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"米粒\",\"species\":\"DOG\"}"))
                .andReturn().getResponse();

        assertThat(created.getStatus()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM memorial WHERE owner_id = ?",
                Integer.class, spoofedActorId)).isZero();

        var memorialId = objectMapper.readTree(created.getContentAsString()).path("data").path("id").asText();
        var denied = mvc.perform(get("/api/v1/memorials/{id}", memorialId)
                        .header("Authorization", "Bearer " + otherUserToken))
                .andReturn().getResponse();
        assertThat(denied.getStatus()).isEqualTo(403);
        assertThat(denied.getContentAsString()).contains("PERMISSION_DENIED");
    }

    @Test
    void ownerListsOnlyTheirOwnMemorials() throws Exception {
        var firstOwnerToken = miniappAccessToken("list-owner-1");
        var secondOwnerToken = miniappAccessToken("list-owner-2");
        mvc.perform(post("/api/v1/memorials")
                        .header("Authorization", "Bearer " + firstOwnerToken)
                        .header("Idempotency-Key", "list-owner-first")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"小满\",\"species\":\"DOG\"}"))
                .andReturn();
        mvc.perform(post("/api/v1/memorials")
                        .header("Authorization", "Bearer " + secondOwnerToken)
                        .header("Idempotency-Key", "list-owner-second")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"奶糖\",\"species\":\"CAT\"}"))
                .andReturn();

        var response = mvc.perform(get("/api/v1/memorials")
                        .header("Authorization", "Bearer " + firstOwnerToken))
                .andReturn().getResponse();
        var data = objectMapper.readTree(response.getContentAsString()).path("data");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(data.size()).isEqualTo(1);
        assertThat(data.get(0).path("pet").path("name").asText()).isEqualTo("小满");
        assertThat(response.getContentAsString()).doesNotContain("奶糖");
    }

    @Test
    void refreshTokenRotatesAndOldRefreshTokenIsRejected() throws Exception {
        var login = miniappLogin("refresh-code-1");
        var refreshToken = login.path("data").path("refresh_token").asText();

        var refreshed = mvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refresh_token\":\"" + refreshToken + "\"}"))
                .andReturn().getResponse();
        var reused = mvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refresh_token\":\"" + refreshToken + "\"}"))
                .andReturn().getResponse();

        assertThat(refreshed.getStatus()).isEqualTo(200);
        assertThat(reused.getStatus()).isEqualTo(401);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM user_session WHERE revoke_reason = 'REUSE_DETECTED'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void staffLoginRequiresTotpWhenEnabled() throws Exception {
        seedOrganization();
        jdbc.update("""
                INSERT INTO org_staff (
                    id, organization_id, username, display_name, password_hash,
                    roles, require_totp, totp_secret_ciphertext, status)
                VALUES (
                    '018f0000-0000-7000-8000-000000000201',
                    '018f0000-0000-7000-8000-000000000200',
                    'totp-admin',
                    'TOTP Admin',
                    ?,
                    'PLATFORM_ADMIN',
                    true,
                    decode('00000000000000000000000000000000', 'hex'),
                    'ACTIVE')
                ON CONFLICT (id) DO NOTHING
                """, ADMIN_PASSWORD_HASH);

        var response = mvc.perform(post("/api/v1/auth/staff/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"totp-admin\",\"password\":\"Admin@12345\"}"))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("TOTP_REQUIRED");
    }

    @Test
    void staffManagementRequiresReauthAndCreatesEncryptedTotpSecret() throws Exception {
        seedAdmin(false);
        var adminToken = staffAccessToken("org-admin", "Admin@12345");
        var body = """
                {
                  "username":"new-staff",
                  "display_name":"纪念顾问",
                  "password":"Staff@12345",
                  "roles":["ORG_STAFF"],
                  "require_totp":true
                }
                """;

        var denied = mvc.perform(post("/api/v1/organizations/{organizationId}/staff", ORG_ID)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse();
        assertThat(denied.getStatus()).isEqualTo(403);
        assertThat(denied.getContentAsString()).contains("REAUTH_REQUIRED");

        reauth(adminToken, "Admin@12345");
        var created = mvc.perform(post("/api/v1/organizations/{organizationId}/staff", ORG_ID)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse();

        assertThat(created.getStatus()).isEqualTo(201);
        var json = objectMapper.readTree(created.getContentAsString());
        var staffId = json.path("data").path("staff").path("id").asText();
        var totpSecret = json.path("data").path("totp_secret").asText();
        assertThat(totpSecret).matches("[A-Z2-7]{32}");
        assertThat(json.path("data").path("totp_setup_uri").asText())
                .startsWith("otpauth://totp/");
        assertThat(jdbc.queryForObject(
                "SELECT password_hash = 'Staff@12345' FROM org_staff WHERE id = ?",
                Boolean.class,
                UUID.fromString(staffId))).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT totp_secret_ciphertext = convert_to(?, 'UTF8') FROM org_staff WHERE id = ?",
                Boolean.class,
                totpSecret,
                UUID.fromString(staffId))).isFalse();

        var listed = mvc.perform(get("/api/v1/organizations/{organizationId}/staff", ORG_ID)
                        .header("Authorization", "Bearer " + adminToken))
                .andReturn().getResponse();
        assertThat(listed.getStatus()).isEqualTo(200);
        assertThat(listed.getContentAsString()).contains("new-staff");
    }

    @Test
    void freezingStaffRevokesExistingSessions() throws Exception {
        seedAdmin(false);
        var adminToken = staffAccessToken("org-admin", "Admin@12345");
        reauth(adminToken, "Admin@12345");
        var created = mvc.perform(post("/api/v1/organizations/{organizationId}/staff", ORG_ID)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"freeze-me",
                                  "display_name":"待冻结员工",
                                  "password":"Staff@12345",
                                  "roles":["ORG_STAFF"],
                                  "require_totp":false
                                }
                                """))
                .andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(201);
        var staffId = UUID.fromString(objectMapper.readTree(created.getContentAsString())
                .path("data").path("staff").path("id").asText());
        var staffToken = staffAccessToken("freeze-me", "Staff@12345");

        var frozen = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/v1/organizations/{organizationId}/staff/{staffId}/status", ORG_ID, staffId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"FROZEN\"}"))
                .andReturn().getResponse();
        assertThat(frozen.getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM user_session WHERE actor_id = ? AND revoke_reason = 'STAFF_FROZEN'",
                Integer.class,
                staffId)).isEqualTo(1);

        var rejected = mvc.perform(get("/api/v1/organizations/{organizationId}/staff", ORG_ID)
                        .header("Authorization", "Bearer " + staffToken))
                .andReturn().getResponse();
        assertThat(rejected.getStatus()).isEqualTo(401);
        assertThat(rejected.getContentAsString()).contains("AUTH_REQUIRED");
    }

    @Test
    void organizationAdminCannotGrantOrManagePlatformAdmin() throws Exception {
        seedAdmin(false);
        seedPlatformAdmin();
        var adminToken = staffAccessToken("org-admin", "Admin@12345");
        reauth(adminToken, "Admin@12345");

        var escalation = mvc.perform(post("/api/v1/organizations/{organizationId}/staff", ORG_ID)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"escalated-admin",
                                  "display_name":"越权账号",
                                  "password":"Staff@12345",
                                  "roles":["PLATFORM_ADMIN"],
                                  "require_totp":true
                                }
                                """))
                .andReturn().getResponse();
        assertThat(escalation.getStatus()).isEqualTo(403);
        assertThat(escalation.getContentAsString()).contains("ROLE_ESCALATION_DENIED");

        var protectedTarget = mvc.perform(patch(
                        "/api/v1/organizations/{organizationId}/staff/{staffId}/status", ORG_ID,
                        UUID.fromString("018f0000-0000-7000-8000-000000000299"))
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"FROZEN\"}"))
                .andReturn().getResponse();
        assertThat(protectedTarget.getStatus()).isEqualTo(403);
        assertThat(protectedTarget.getContentAsString()).contains("STAFF_TARGET_PROTECTED");
    }

    @Test
    void organizationInviteCanBeClaimedByOwnerWithoutLeakingToken() throws Exception {
        seedAdmin(false);
        seedStores();
        var adminToken = staffAccessToken("org-admin", "Admin@12345");
        var created = mvc.perform(post("/api/v1/organizations/{organizationId}/memorial-invites", ORG_ID)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", "invite-create-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "store_id":"018f0000-0000-7000-8000-000000000210",
                                  "name":"小满",
                                  "species":"DOG",
                                  "death_date":"2026-08-21",
                                  "epitaph":"谢谢你陪我们回家"
                                }
                                """))
                .andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(201);
        var createdJson = objectMapper.readTree(created.getContentAsString());
        var token = createdJson.path("data").path("claim_token").asText();
        var memorialId = createdJson.path("data").path("invite").path("memorial_id").asText();
        assertThat(token).hasSizeGreaterThan(32);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM memorial WHERE id = ? AND owner_id IS NULL AND source_type = 'ORG'",
                Integer.class,
                UUID.fromString(memorialId))).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM memorial_invite WHERE claim_token_hash = convert_to(?, 'UTF8')",
                Integer.class,
                token)).isZero();

        var ownerToken = miniappAccessToken("claim-owner-1");
        var claimed = mvc.perform(post("/api/v1/memorial-invites/claim")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"claim_token\":\"" + token + "\"}"))
                .andReturn().getResponse();
        assertThat(claimed.getStatus()).isEqualTo(200);
        assertThat(claimed.getContentAsString()).contains("CLAIMED");

        var readable = mvc.perform(get("/api/v1/memorials/{id}", memorialId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(readable.getStatus()).isEqualTo(200);
        assertThat(readable.getContentAsString()).contains("小满");

        var otherOwnerToken = miniappAccessToken("claim-owner-2");
        var repeated = mvc.perform(post("/api/v1/memorial-invites/claim")
                        .header("Authorization", "Bearer " + otherOwnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"claim_token\":\"" + token + "\"}"))
                .andReturn().getResponse();
        assertThat(repeated.getStatus()).isEqualTo(404);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM memorial_invite WHERE status = 'CLAIMED' AND claimed_by_user_id IS NOT NULL",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void ownerCanEditClaimedMemorialAndFieldsStayEncrypted() throws Exception {
        seedAdmin(false);
        seedStores();
        var adminToken = staffAccessToken("org-admin", "Admin@12345");
        var created = mvc.perform(post("/api/v1/organizations/{organizationId}/memorial-invites", ORG_ID)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", "invite-edit-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "store_id":"018f0000-0000-7000-8000-000000000210",
                                  "name":"小满",
                                  "species":"DOG"
                                }
                                """))
                .andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(201);
        var createdJson = objectMapper.readTree(created.getContentAsString());
        var token = createdJson.path("data").path("claim_token").asText();
        var memorialId = UUID.fromString(createdJson.path("data").path("invite").path("memorial_id").asText());
        var ownerToken = miniappAccessToken("edit-owner-1");
        var otherOwnerToken = miniappAccessToken("edit-owner-2");
        var claimed = mvc.perform(post("/api/v1/memorial-invites/claim")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"claim_token\":\"" + token + "\"}"))
                .andReturn().getResponse();
        assertThat(claimed.getStatus()).isEqualTo(200);

        var denied = mvc.perform(patch("/api/v1/memorials/{id}", memorialId)
                        .header("Authorization", "Bearer " + otherOwnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"不是你的",
                                  "species":"CAT"
                                }
                                """))
                .andReturn().getResponse();
        assertThat(denied.getStatus()).isEqualTo(403);

        var updated = mvc.perform(patch("/api/v1/memorials/{id}", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"小满满",
                                  "species":"DOG",
                                  "breed":"金毛",
                                  "sex":"FEMALE",
                                  "birth_date":"2018-05-01",
                                  "death_date":"2026-08-21",
                                  "epitaph":"我们会带着爱继续生活"
                                }
                                """))
                .andReturn().getResponse();

        assertThat(updated.getStatus()).isEqualTo(200);
        assertThat(updated.getContentAsString()).contains("小满满").contains("金毛");
        assertThat(jdbc.queryForObject(
                "SELECT name_ciphertext = convert_to('小满满', 'UTF8') FROM pet_profile WHERE memorial_id = ?",
                Boolean.class,
                memorialId)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT epitaph_ciphertext = convert_to('我们会带着爱继续生活', 'UTF8') FROM pet_profile WHERE memorial_id = ?",
                Boolean.class,
                memorialId)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT version FROM memorial WHERE id = ?",
                Integer.class,
                memorialId)).isEqualTo(2);
    }

    @Test
    void storeStaffCannotCreateInviteForAnotherStore() throws Exception {
        seedOrganization();
        seedStores();
        jdbc.update("""
                INSERT INTO org_staff (
                    id, organization_id, store_id, username, display_name, password_hash,
                    roles, require_totp, status)
                VALUES (
                    '018f0000-0000-7000-8000-000000000212',
                    ?, ?, 'store-staff', '门店员工', ?, 'ORG_STAFF', false, 'ACTIVE')
                """, ORG_ID, STORE_ID, ADMIN_PASSWORD_HASH);
        var staffToken = staffAccessToken("store-staff", "Admin@12345");

        var denied = mvc.perform(post("/api/v1/organizations/{organizationId}/memorial-invites", ORG_ID)
                        .header("Authorization", "Bearer " + staffToken)
                        .header("Idempotency-Key", "invite-cross-store")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "store_id":"018f0000-0000-7000-8000-000000000211",
                                  "name":"雪球",
                                  "species":"CAT"
                                }
                                """))
                .andReturn().getResponse();

        assertThat(denied.getStatus()).isEqualTo(403);
        assertThat(denied.getContentAsString()).contains("PERMISSION_DENIED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM memorial_invite", Integer.class)).isZero();
    }

    @Test
    void ownerRegistersMediaAndCreatesTimelineEntryWithEncryptedContent() throws Exception {
        var ownerToken = miniappAccessToken("media-owner-1");
        var created = mvc.perform(post("/api/v1/memorials")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "create-media-owner-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"小橘\",\"species\":\"CAT\",\"epitaph\":\"谢谢你来过\"}"))
                .andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(201);
        var memorialId = UUID.fromString(objectMapper.readTree(created.getContentAsString()).path("data").path("id").asText());

        var media = mvc.perform(post("/api/v1/memorials/{id}/media", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "media_type":"IMAGE",
                                  "object_key":"local/uploads/xiaoju-first-photo.jpg",
                                  "original_filename":"小橘第一次回家.jpg",
                                  "content_type":"image/jpeg",
                                  "byte_size":1024,
                                  "width":1200,
                                  "height":800
                                }
                                """))
                .andReturn().getResponse();
        assertThat(media.getStatus()).isEqualTo(201);
        var mediaJson = objectMapper.readTree(media.getContentAsString()).path("data");
        var mediaId = UUID.fromString(mediaJson.path("id").asText());
        assertThat(mediaJson.path("status").asText()).isEqualTo("READY");
        assertThat(mediaJson.path("moderation_status").asText()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject(
                "SELECT image_count FROM memorial WHERE id = ?",
                Integer.class,
                memorialId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT storage_bytes FROM memorial WHERE id = ?",
                Long.class,
                memorialId)).isEqualTo(1024L);
        assertThat(jdbc.queryForObject(
                "SELECT original_filename_ciphertext = convert_to('小橘第一次回家.jpg', 'UTF8') FROM media_asset WHERE id = ?",
                Boolean.class,
                mediaId)).isFalse();

        var entry = mvc.perform(post("/api/v1/memorials/{id}/entries", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "entry_type":"NOTE",
                                  "title":"第一次回家",
                                  "body":"那天你钻进纸箱里睡着了，我们第一次觉得家完整了。",
                                  "occurred_on":"2020-05-01",
                                  "media_ids":["%s"]
                                }
                                """.formatted(mediaId)))
                .andReturn().getResponse();
        assertThat(entry.getStatus()).isEqualTo(201);
        assertThat(entry.getContentAsString())
                .contains("第一次回家")
                .contains("那天你钻进纸箱里睡着了")
                .contains("local/uploads/xiaoju-first-photo.jpg");
        var entryId = UUID.fromString(objectMapper.readTree(entry.getContentAsString()).path("data").path("id").asText());
        assertThat(jdbc.queryForObject(
                "SELECT body_ciphertext = convert_to('那天你钻进纸箱里睡着了，我们第一次觉得家完整了。', 'UTF8') FROM memorial_entry WHERE id = ?",
                Boolean.class,
                entryId)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM memorial_entry_media WHERE entry_id = ? AND media_id = ?",
                Integer.class,
                entryId,
                mediaId)).isEqualTo(1);

        var listed = mvc.perform(get("/api/v1/memorials/{id}/entries", memorialId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(listed.getStatus()).isEqualTo(200);
        assertThat(listed.getContentAsString()).contains("第一次回家").contains("xiaoju-first-photo.jpg");
    }

    @Test
    void ownerPreparesAndCompletesSignedUploadOnlyOnceAndEnqueuesModeration() throws Exception {
        var ownerToken = miniappAccessToken("upload-owner-1");
        var memorialId = createMemorial(ownerToken, "create-upload-owner-1", "点点", "DOG");

        var prepared = mvc.perform(post("/api/v1/memorials/{id}/media/upload-intents", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "media_type":"IMAGE",
                                  "original_filename":"点点在草地.jpg",
                                  "content_type":"image/jpeg",
                                  "byte_size":2048,
                                  "width":1600,
                                  "height":1200
                                }
                                """))
                .andReturn().getResponse();
        assertThat(prepared.getStatus()).isEqualTo(201);
        var intent = objectMapper.readTree(prepared.getContentAsString()).path("data");
        var intentId = UUID.fromString(intent.path("id").asText());
        var completionProof = intent.path("completion_proof").asText();
        assertThat(intent.path("upload_url").asText()).startsWith("local://uploads/memorials/");
        assertThat(intent.path("object_key").asText()).endsWith(".jpg");
        assertThat(completionProof).isNotBlank();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM media_asset WHERE memorial_id = ?", Integer.class, memorialId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT image_count FROM memorial WHERE id = ?", Integer.class, memorialId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT original_filename_ciphertext = convert_to('点点在草地.jpg', 'UTF8') FROM media_upload_intent WHERE id = ?",
                Boolean.class,
                intentId)).isFalse();

        var invalid = mvc.perform(post(
                        "/api/v1/memorials/{id}/media/upload-intents/{intentId}/complete", memorialId, intentId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completion_proof\":\"invalid-proof\"}"))
                .andReturn().getResponse();
        assertThat(invalid.getStatus()).isEqualTo(403);
        assertThat(invalid.getContentAsString()).contains("UPLOAD_PROOF_INVALID");

        var completionBody = "{\"completion_proof\":\"" + completionProof + "\"}";
        var completed = mvc.perform(post(
                        "/api/v1/memorials/{id}/media/upload-intents/{intentId}/complete", memorialId, intentId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completionBody))
                .andReturn().getResponse();
        var completedAgain = mvc.perform(post(
                        "/api/v1/memorials/{id}/media/upload-intents/{intentId}/complete", memorialId, intentId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completionBody))
                .andReturn().getResponse();

        assertThat(completed.getStatus()).isEqualTo(200);
        assertThat(completedAgain.getStatus()).isEqualTo(200);
        var mediaId = objectMapper.readTree(completed.getContentAsString()).path("data").path("id").asText();
        assertThat(objectMapper.readTree(completedAgain.getContentAsString()).path("data").path("id").asText())
                .isEqualTo(mediaId);
        assertThat(completed.getContentAsString()).contains("UPLOADED").contains("PENDING");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM media_asset WHERE memorial_id = ?", Integer.class, memorialId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT image_count FROM memorial WHERE id = ?", Integer.class, memorialId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT storage_bytes FROM memorial WHERE id = ?", Long.class, memorialId)).isEqualTo(2048L);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM async_task WHERE task_type = 'MEDIA_MODERATION_REQUESTED' AND status = 'PENDING'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void ownerCannotAttachAnotherOwnersMediaToTimelineEntry() throws Exception {
        var firstOwnerToken = miniappAccessToken("media-owner-2");
        var secondOwnerToken = miniappAccessToken("media-owner-3");
        var firstMemorial = createMemorial(firstOwnerToken, "create-cross-media-1", "小白", "DOG");
        var secondMemorial = createMemorial(secondOwnerToken, "create-cross-media-2", "豆豆", "CAT");
        var media = mvc.perform(post("/api/v1/memorials/{id}/media", firstMemorial)
                        .header("Authorization", "Bearer " + firstOwnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "media_type":"IMAGE",
                                  "object_key":"local/uploads/other-owner.jpg",
                                  "content_type":"image/jpeg",
                                  "byte_size":512
                                }
                                """))
                .andReturn().getResponse();
        assertThat(media.getStatus()).isEqualTo(201);
        var mediaId = objectMapper.readTree(media.getContentAsString()).path("data").path("id").asText();

        var denied = mvc.perform(post("/api/v1/memorials/{id}/entries", secondMemorial)
                        .header("Authorization", "Bearer " + secondOwnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "entry_type":"NOTE",
                                  "body":"试图关联别人的照片",
                                  "media_ids":["%s"]
                                }
                                """.formatted(mediaId)))
                .andReturn().getResponse();

        assertThat(denied.getStatus()).isEqualTo(404);
        assertThat(denied.getContentAsString()).contains("MEDIA_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM memorial_entry", Integer.class)).isZero();
    }

    @Test
    void moderationReasonIsEncryptedRejectedMediaCannotBeCoverAndDeleteReclaimsUsage() throws Exception {
        var ownerToken = miniappAccessToken("lifecycle-owner-1");
        var memorialId = createMemorial(ownerToken, "create-lifecycle-owner-1", "布丁", "CAT");
        var media = mvc.perform(post("/api/v1/memorials/{id}/media", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "media_type":"IMAGE",
                                  "object_key":"local/uploads/pudding-cover.jpg",
                                  "original_filename":"布丁封面.jpg",
                                  "content_type":"image/jpeg",
                                  "byte_size":4096
                                }
                                """))
                .andReturn().getResponse();
        var mediaId = UUID.fromString(objectMapper.readTree(media.getContentAsString()).path("data").path("id").asText());

        seedPlatformAdmin();
        var adminToken = staffAccessToken("platform-admin", "Admin@12345");
        reauth(adminToken, "Admin@12345");
        var rejected = mvc.perform(post("/api/v1/admin/media/{mediaId}/moderation-results", mediaId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "decision":"REJECTED",
                                  "risk_level":"L2",
                                  "reason":"图片包含不适合公开展示的信息，请更换后重试。",
                                  "source":"MANUAL",
                                  "rule_version":"manual-v1"
                                }
                                """))
                .andReturn().getResponse();
        assertThat(rejected.getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject(
                "SELECT rejection_reason_ciphertext = convert_to('图片包含不适合公开展示的信息，请更换后重试。', 'UTF8') FROM media_asset WHERE id = ?",
                Boolean.class,
                mediaId)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM media_moderation_event WHERE media_id = ? AND decision = 'REJECTED'",
                Integer.class,
                mediaId)).isEqualTo(1);

        var ownerList = mvc.perform(get("/api/v1/memorials/{id}/media", memorialId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(ownerList.getContentAsString())
                .contains("REJECTED")
                .contains("L2")
                .contains("请更换后重试");
        var deniedCover = mvc.perform(put("/api/v1/memorials/{id}/media/{mediaId}/cover", memorialId, mediaId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(deniedCover.getStatus()).isEqualTo(409);
        assertThat(deniedCover.getContentAsString()).contains("COVER_MEDIA_NOT_ELIGIBLE");

        var passed = mvc.perform(post("/api/v1/admin/media/{mediaId}/moderation-results", mediaId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"PASSED\",\"risk_level\":\"L0\",\"source\":\"MANUAL\"}"))
                .andReturn().getResponse();
        assertThat(passed.getStatus()).isEqualTo(200);
        var cover = mvc.perform(put("/api/v1/memorials/{id}/media/{mediaId}/cover", memorialId, mediaId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(cover.getStatus()).isEqualTo(200);
        assertThat(cover.getContentAsString()).contains("\"cover\":true");

        var entry = mvc.perform(post("/api/v1/memorials/{id}/entries", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"entry_type":"NOTE","body":"和布丁一起晒太阳","media_ids":["%s"]}
                                """.formatted(mediaId)))
                .andReturn().getResponse();
        var entryId = UUID.fromString(objectMapper.readTree(entry.getContentAsString()).path("data").path("id").asText());

        var deleted = mvc.perform(delete("/api/v1/memorials/{id}/media/{mediaId}", memorialId, mediaId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(deleted.getStatus()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT cover_media_id FROM pet_profile WHERE memorial_id = ?", UUID.class, memorialId))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT image_count FROM memorial WHERE id = ?", Integer.class, memorialId)).isZero();
        assertThat(jdbc.queryForObject("SELECT storage_bytes FROM memorial WHERE id = ?", Long.class, memorialId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM memorial_entry_media WHERE entry_id = ?", Integer.class, entryId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM async_task WHERE task_type = 'MEDIA_OBJECT_DELETE_REQUESTED'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void ownerUpdatesAndDeletesTimelineEntry() throws Exception {
        var ownerToken = miniappAccessToken("entry-owner-1");
        var memorialId = createMemorial(ownerToken, "create-entry-owner-1", "年糕", "DOG");
        var created = mvc.perform(post("/api/v1/memorials/{id}/entries", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entry_type\":\"NOTE\",\"title\":\"旧标题\",\"body\":\"旧正文\"}"))
                .andReturn().getResponse();
        var entryId = UUID.fromString(objectMapper.readTree(created.getContentAsString()).path("data").path("id").asText());

        var updated = mvc.perform(patch("/api/v1/memorials/{id}/entries/{entryId}", memorialId, entryId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "entry_type":"MILESTONE",
                                  "title":"第一次见面",
                                  "body":"那天年糕主动把爪子放在我手上。",
                                  "occurred_on":"2019-10-02",
                                  "media_ids":[]
                                }
                                """))
                .andReturn().getResponse();
        assertThat(updated.getStatus()).isEqualTo(200);
        assertThat(updated.getContentAsString()).contains("第一次见面").contains("主动把爪子");
        assertThat(jdbc.queryForObject(
                "SELECT body_ciphertext = convert_to('那天年糕主动把爪子放在我手上。', 'UTF8') FROM memorial_entry WHERE id = ?",
                Boolean.class,
                entryId)).isFalse();

        var deleted = mvc.perform(delete("/api/v1/memorials/{id}/entries/{entryId}", memorialId, entryId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(deleted.getStatus()).isEqualTo(204);
        var listed = mvc.perform(get("/api/v1/memorials/{id}/entries", memorialId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(listed.getStatus()).isEqualTo(200);
        assertThat(objectMapper.readTree(listed.getContentAsString()).path("data").size()).isZero();
    }

    @Test
    void shareLinkReturnsOnlyApprovedPublicProjectionAndRevocationIsImmediate() throws Exception {
        var ownerToken = miniappAccessToken("share-owner-1");
        var memorialId = createMemorial(ownerToken, "create-share-owner-1", "桃桃", "CAT");
        var media = mvc.perform(post("/api/v1/memorials/{id}/media", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "media_type":"IMAGE",
                                  "object_key":"local/uploads/taotao-approved.jpg",
                                  "content_type":"image/jpeg",
                                  "byte_size":800
                                }
                                """))
                .andReturn().getResponse();
        var mediaId = UUID.fromString(objectMapper.readTree(media.getContentAsString()).path("data").path("id").asText());
        jdbc.update("""
                UPDATE media_asset
                   SET status = 'READY', moderation_status = 'PASSED', moderation_risk_level = 'L0', moderated_at = now()
                 WHERE id = ?
                """, mediaId);
        var cover = mvc.perform(put("/api/v1/memorials/{id}/media/{mediaId}/cover", memorialId, mediaId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(cover.getStatus()).isEqualTo(200);

        var approvedEntry = mvc.perform(post("/api/v1/memorials/{id}/entries", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "entry_type":"MILESTONE",
                                  "title":"第一次回家",
                                  "body":"桃桃在车上一直把头靠在我的手边。",
                                  "occurred_on":"2021-03-06",
                                  "media_ids":["%s"]
                                }
                                """.formatted(mediaId)))
                .andReturn().getResponse();
        var approvedEntryId = UUID.fromString(
                objectMapper.readTree(approvedEntry.getContentAsString()).path("data").path("id").asText());
        jdbc.update("""
                UPDATE memorial_entry
                   SET moderation_status = 'PASSED', moderation_risk_level = 'L0', moderated_at = now()
                 WHERE id = ?
                """, approvedEntryId);
        mvc.perform(post("/api/v1/memorials/{id}/entries", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entry_type\":\"NOTE\",\"body\":\"这条仍在审核中，不应被访客看到。\"}"))
                .andReturn();

        var createdLink = mvc.perform(post("/api/v1/memorials/{id}/share-links", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scope\":\"VIEW_ONLY\",\"expiration\":\"7D\"}"))
                .andReturn().getResponse();
        assertThat(createdLink.getStatus()).isEqualTo(201);
        var link = objectMapper.readTree(createdLink.getContentAsString()).path("data");
        var linkId = UUID.fromString(link.path("id").asText());
        var token = link.path("token").asText();
        assertThat(token).hasSizeGreaterThanOrEqualTo(40);
        assertThat(jdbc.queryForObject(
                "SELECT token_hash = convert_to(?, 'UTF8') FROM share_link WHERE id = ?",
                Boolean.class,
                token,
                linkId)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT status || ':' || privacy_level FROM memorial WHERE id = ?",
                String.class,
                memorialId)).isEqualTo("ACTIVE:LINK");

        var publicView = mvc.perform(get("/api/v1/public/shares/{token}", token))
                .andReturn().getResponse();
        assertThat(publicView.getStatus()).isEqualTo(200);
        assertThat(publicView.getContentAsString())
                .contains("桃桃")
                .contains("第一次回家")
                .contains("桃桃在车上")
                .contains("local://media/local/uploads/taotao-approved.jpg")
                .doesNotContain("仍在审核中")
                .doesNotContain("owner_id")
                .doesNotContain("object_key")
                .doesNotContain("moderation_status");

        var revoked = mvc.perform(delete("/api/v1/memorials/{id}/share-links/{linkId}", memorialId, linkId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(revoked.getStatus()).isEqualTo(204);
        var afterRevoke = mvc.perform(get("/api/v1/public/shares/{token}", token))
                .andReturn().getResponse();
        assertThat(afterRevoke.getStatus()).isEqualTo(410);
        assertThat(afterRevoke.getContentAsString()).contains("SHARE_LINK_INVALID");
        assertThat(jdbc.queryForObject(
                "SELECT privacy_level FROM memorial WHERE id = ?", String.class, memorialId)).isEqualTo("PRIVATE");
    }

    @Test
    void commentShareUsesGuestSessionDeduplicatesCandlesModeratesMessagesAndRevokesImmediately() throws Exception {
        var ownerToken = miniappAccessToken("visitor-owner-1");
        var memorialId = createMemorial(ownerToken, "create-visitor-owner-1", "点点", "DOG");
        var createdLink = mvc.perform(post("/api/v1/memorials/{id}/share-links", memorialId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scope\":\"VIEW_COMMENT\",\"expiration\":\"7D\"}"))
                .andReturn().getResponse();
        assertThat(createdLink.getStatus()).isEqualTo(201);
        var link = objectMapper.readTree(createdLink.getContentAsString()).path("data");
        var linkId = UUID.fromString(link.path("id").asText());
        var shareToken = link.path("token").asText();

        var sessionResponse = mvc.perform(post("/api/v1/public/shares/{token}/guest-sessions", shareToken)
                        .header("User-Agent", "integration-test"))
                .andReturn().getResponse();
        assertThat(sessionResponse.getStatus()).isEqualTo(200);
        var guestToken = objectMapper.readTree(sessionResponse.getContentAsString())
                .path("data").path("guest_token").asText();
        assertThat(guestToken).hasSizeGreaterThanOrEqualTo(40);
        assertThat(jdbc.queryForObject(
                "SELECT token_hash = convert_to(?, 'UTF8') FROM guest_session", Boolean.class, guestToken)).isFalse();

        var firstCandle = mvc.perform(post("/api/v1/public/interactions/candles")
                        .header("X-Guest-Session", guestToken))
                .andReturn().getResponse();
        var secondCandle = mvc.perform(post("/api/v1/public/interactions/candles")
                        .header("X-Guest-Session", guestToken))
                .andReturn().getResponse();
        assertThat(firstCandle.getStatus()).isEqualTo(200);
        assertThat(objectMapper.readTree(firstCandle.getContentAsString()).path("data").path("candle_count").asInt())
                .isEqualTo(1);
        assertThat(objectMapper.readTree(secondCandle.getContentAsString()).path("data").path("already_offered_today").asBoolean())
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM visitor_candle", Integer.class)).isEqualTo(1);

        var messageResponse = mvc.perform(post("/api/v1/public/interactions/messages")
                        .header("X-Guest-Session", guestToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"点点的朋友\",\"body\":\"谢谢你带来的所有快乐。\"}"))
                .andReturn().getResponse();
        assertThat(messageResponse.getStatus()).isEqualTo(202);
        var messageId = UUID.fromString(objectMapper.readTree(messageResponse.getContentAsString())
                .path("data").path("id").asText());
        assertThat(jdbc.queryForObject(
                "SELECT body_ciphertext = convert_to('谢谢你带来的所有快乐。', 'UTF8') FROM visitor_message WHERE id = ?",
                Boolean.class, messageId)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM async_task WHERE task_type = 'VISITOR_MESSAGE_MODERATION_REQUESTED' AND payload ->> 'message_id' = ?",
                Integer.class, messageId.toString())).isEqualTo(1);
        for (var index = 0; index < 2; index++) {
            var allowed = mvc.perform(post("/api/v1/public/interactions/messages")
                            .header("X-Guest-Session", guestToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"另一条待审核留言" + index + "\"}"))
                    .andReturn().getResponse();
            assertThat(allowed.getStatus()).isEqualTo(202);
        }
        var rateLimited = mvc.perform(post("/api/v1/public/interactions/messages")
                        .header("X-Guest-Session", guestToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"超过每小时限额\"}"))
                .andReturn().getResponse();
        assertThat(rateLimited.getStatus()).isEqualTo(429);
        assertThat(rateLimited.getContentAsString()).contains("RATE_LIMITED");
        jdbc.update("""
                UPDATE visitor_message
                   SET status = 'PASSED', moderation_risk_level = 'L0', moderated_at = now()
                 WHERE id = ?
                """, messageId);

        var publicView = mvc.perform(get("/api/v1/public/shares/{token}", shareToken))
                .andReturn().getResponse();
        assertThat(publicView.getStatus()).isEqualTo(200);
        assertThat(publicView.getContentAsString())
                .contains("\"candle_count\":1")
                .contains("点点的朋友")
                .contains("谢谢你带来的所有快乐")
                .doesNotContain("guest_session_id");

        for (var index = 0; index < 3; index++) {
            var nextSession = mvc.perform(post("/api/v1/public/shares/{token}/guest-sessions", shareToken)
                            .header("User-Agent", "reporter-" + index))
                    .andReturn().getResponse();
            var reporterToken = objectMapper.readTree(nextSession.getContentAsString())
                    .path("data").path("guest_token").asText();
            var report = mvc.perform(post("/api/v1/public/interactions/messages/{id}/reports", messageId)
                            .header("X-Guest-Session", reporterToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"内容不合适\"}"))
                    .andReturn().getResponse();
            assertThat(report.getStatus()).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject(
                "SELECT status || ':' || report_count FROM visitor_message WHERE id = ?",
                String.class, messageId)).isEqualTo("PENDING:3");
        var hiddenAfterReports = mvc.perform(get("/api/v1/public/shares/{token}", shareToken))
                .andReturn().getResponse();
        assertThat(hiddenAfterReports.getContentAsString()).doesNotContain("谢谢你带来的所有快乐");
        var ownerMessages = mvc.perform(get("/api/v1/memorials/{id}/visitor-messages", memorialId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(ownerMessages.getStatus()).isEqualTo(200);
        assertThat(ownerMessages.getContentAsString()).contains("谢谢你带来的所有快乐").contains("\"report_count\":3");
        var deletedMessage = mvc.perform(delete(
                        "/api/v1/memorials/{id}/visitor-messages/{messageId}", memorialId, messageId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(deletedMessage.getStatus()).isEqualTo(204);
        assertThat(jdbc.queryForObject(
                "SELECT status FROM visitor_message WHERE id = ?", String.class, messageId)).isEqualTo("DELETED");

        var revoked = mvc.perform(delete("/api/v1/memorials/{id}/share-links/{linkId}", memorialId, linkId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse();
        assertThat(revoked.getStatus()).isEqualTo(204);
        var afterRevoke = mvc.perform(post("/api/v1/public/interactions/candles")
                        .header("X-Guest-Session", guestToken))
                .andReturn().getResponse();
        assertThat(afterRevoke.getStatus()).isEqualTo(401);
        assertThat(afterRevoke.getContentAsString()).contains("GUEST_SESSION_INVALID");
    }

    private static String migrationDirectory() {
        var cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (cursor != null) {
            var candidate = cursor.resolve("database").resolve("migrations");
            if (Files.isDirectory(candidate)) {
                return candidate.toString().replace('\\', '/');
            }
            cursor = cursor.getParent();
        }
        throw new IllegalStateException("database/migrations directory not found");
    }

    private String miniappAccessToken(String code) throws Exception {
        return miniappLogin(code).path("data").path("access_token").asText();
    }

    private JsonNode miniappLogin(String code) throws Exception {
        var response = mvc.perform(post("/api/v1/auth/wechat-miniapp/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"nickname\":\"测试主人\"}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return objectMapper.readTree(response.getContentAsString());
    }

    private void seedAdmin(boolean requireTotp) {
        seedOrganization();
        jdbc.update("""
                INSERT INTO org_staff (
                    id, organization_id, username, display_name, password_hash,
                    roles, require_totp, totp_secret_ciphertext, status)
                VALUES (?, ?, 'org-admin', '机构管理员', ?, 'ORG_ADMIN', ?, NULL, 'ACTIVE')
                ON CONFLICT (id) DO NOTHING
                """, ADMIN_ID, ORG_ID, ADMIN_PASSWORD_HASH, requireTotp);
    }

    private void seedOrganization() {
        jdbc.update("""
                INSERT INTO organization (id, name, status)
                VALUES (?, '测试机构', 'ACTIVE')
                ON CONFLICT (id) DO NOTHING
                """, ORG_ID);
    }

    private void seedPlatformAdmin() {
        seedOrganization();
        jdbc.update("""
                INSERT INTO org_staff (
                    id, organization_id, username, display_name, password_hash,
                    roles, require_totp, status)
                VALUES (
                    '018f0000-0000-7000-8000-000000000299', ?,
                    'platform-admin', '平台审核管理员', ?, 'PLATFORM_ADMIN', false, 'ACTIVE')
                """, ORG_ID, ADMIN_PASSWORD_HASH);
    }

    private void seedStores() {
        jdbc.update("""
                INSERT INTO org_store (id, organization_id, name, status)
                VALUES (?, ?, '一号门店', 'ACTIVE')
                ON CONFLICT (id) DO NOTHING
                """, STORE_ID, ORG_ID);
        jdbc.update("""
                INSERT INTO org_store (id, organization_id, name, status)
                VALUES (?, ?, '二号门店', 'ACTIVE')
                ON CONFLICT (id) DO NOTHING
                """, OTHER_STORE_ID, ORG_ID);
    }

    private String staffAccessToken(String username, String password) throws Exception {
        var response = mvc.perform(post("/api/v1/auth/staff/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return objectMapper.readTree(response.getContentAsString()).path("data").path("access_token").asText();
    }

    private void reauth(String accessToken, String password) throws Exception {
        var response = mvc.perform(post("/api/v1/auth/staff/reauth")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + password + "\"}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    private UUID createMemorial(String accessToken, String idempotencyKey, String name, String species) throws Exception {
        var response = mvc.perform(post("/api/v1/memorials")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"species\":\"" + species + "\"}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(201);
        return UUID.fromString(objectMapper.readTree(response.getContentAsString()).path("data").path("id").asText());
    }
}
