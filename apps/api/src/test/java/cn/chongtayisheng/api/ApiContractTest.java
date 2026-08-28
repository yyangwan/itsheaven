package cn.chongtayisheng.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import cn.chongtayisheng.api.auth.AuditService;
import cn.chongtayisheng.api.auth.CurrentActorProvider;
import cn.chongtayisheng.api.config.GlobalExceptionHandler;
import cn.chongtayisheng.api.config.IdempotencyService;
import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.api.memorial.MemorialController;
import cn.chongtayisheng.memorial.application.MemorialApplicationService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ApiContractTest {
    @Test
    void missingActorReturnsStableErrorEnvelopeAndRequestId() throws Exception {
        var service = new MemorialApplicationService(
                new cn.chongtayisheng.memorial.application.MemorialRepository() {
                    public cn.chongtayisheng.memorial.domain.Memorial save(
                            cn.chongtayisheng.memorial.domain.Memorial memorial) { return memorial; }
                    public cn.chongtayisheng.memorial.domain.Memorial update(
                            cn.chongtayisheng.memorial.domain.Memorial memorial) { return memorial; }
                    public Optional<cn.chongtayisheng.memorial.domain.Memorial> findById(UUID id) {
                        return Optional.empty();
                    }
                    public List<cn.chongtayisheng.memorial.domain.Memorial> findByOwnerId(UUID ownerId, int limit) {
                        return List.of();
                    }
                },
                UUID::randomUUID,
                Clock.fixed(Instant.parse("2026-08-25T00:00:00Z"), ZoneOffset.UTC));
        var idempotency = new IdempotencyService(null, null);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new MemorialController(
                        service, idempotency, new CurrentActorProvider(), mock(AuditService.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilter(new RequestIdFilter(new cn.chongtayisheng.common.id.UuidV7Generator()))
                .build();

        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/memorials/{id}", UUID.randomUUID()))
                .andReturn().getResponse();

        assertThat(result.getStatus()).isEqualTo(401);
        assertThat(result.getHeader("X-Request-Id")).startsWith("req_");
        assertThat(result.getContentAsString()).contains("AUTH_REQUIRED").doesNotContain("stackTrace");
    }
}
