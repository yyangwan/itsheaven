package cn.chongtayisheng.memorial.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.memorial.domain.Memorial;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MemorialApplicationServiceTest {
    private final UUID ownerId = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private final UUID memorialId = UUID.fromString("018f0000-0000-7000-8000-000000000002");
    private final InMemoryRepository repository = new InMemoryRepository();
    private final MemorialApplicationService service = new MemorialApplicationService(
            repository,
            () -> memorialId,
            Clock.fixed(Instant.parse("2026-08-25T00:00:00Z"), ZoneOffset.UTC));

    @Test
    void createsPrivateDraftWithOneYearFreeRetention() {
        var created = service.create(new CreateMemorialCommand(
                ownerId, "团团", "cat", null, null,
                LocalDate.parse("2012-06-01"), LocalDate.parse("2026-08-20"), "永远想念你"));

        assertEquals(memorialId, created.id());
        assertEquals(Memorial.Status.DRAFT, created.status());
        assertEquals(Memorial.PrivacyLevel.PRIVATE, created.privacyLevel());
        assertEquals(Memorial.PlanType.FREE, created.planType());
        assertEquals("CAT", created.pet().species());
        assertEquals(Instant.parse("2027-08-25T00:00:00Z"), created.retentionUntil());
    }

    @Test
    void rejectsImpossibleLifeDates() {
        var error = assertThrows(BusinessException.class, () -> service.create(new CreateMemorialCommand(
                ownerId, "团团", "CAT", null, null,
                LocalDate.parse("2026-08-21"), LocalDate.parse("2026-08-20"), null)));

        assertEquals("VALIDATION_FAILED", error.code());
    }

    @Test
    void preventsAnotherUserFromReadingOwnerView() {
        service.create(new CreateMemorialCommand(ownerId, "团团", "CAT", null, null, null, null, null));

        var error = assertThrows(BusinessException.class,
                () -> service.getOwned(memorialId, UUID.randomUUID()));

        assertEquals("PERMISSION_DENIED", error.code());
    }

    private static final class InMemoryRepository implements MemorialRepository {
        private final HashMap<UUID, Memorial> records = new HashMap<>();

        @Override
        public Memorial save(Memorial memorial) {
            records.put(memorial.id(), memorial);
            return memorial;
        }

        @Override
        public Memorial update(Memorial memorial) {
            records.put(memorial.id(), memorial);
            return memorial;
        }

        @Override
        public Optional<Memorial> findById(UUID id) {
            return Optional.ofNullable(records.get(id));
        }

        @Override
        public List<Memorial> findByOwnerId(UUID ownerId, int limit) {
            return records.values().stream().filter(item -> ownerId.equals(item.ownerId())).limit(limit).toList();
        }
    }
}
