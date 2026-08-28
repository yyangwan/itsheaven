package cn.chongtayisheng.memorial.application;

import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.common.id.IdGenerator;
import cn.chongtayisheng.memorial.domain.Memorial;
import java.time.Clock;
import java.time.Period;
import java.util.Locale;
import java.util.List;
import java.util.UUID;

public final class MemorialApplicationService {
    private static final Period FREE_RETENTION = Period.ofYears(1);

    private final MemorialRepository repository;
    private final IdGenerator idGenerator;
    private final Clock clock;

    public MemorialApplicationService(MemorialRepository repository, IdGenerator idGenerator, Clock clock) {
        this.repository = repository;
        this.idGenerator = idGenerator;
        this.clock = clock;
    }

    public Memorial create(CreateMemorialCommand command) {
        validate(command);
        var now = clock.instant();
        var pet = new Memorial.PetProfile(
                command.name().trim(),
                command.species().trim().toUpperCase(Locale.ROOT),
                trimToNull(command.breed()),
                trimToNull(command.sex()),
                command.birthDate(),
                command.deathDate(),
                trimToNull(command.epitaph()));
        var memorial = new Memorial(
                idGenerator.next(),
                command.ownerId(),
                Memorial.SourceType.SELF,
                Memorial.Status.DRAFT,
                Memorial.PrivacyLevel.PRIVATE,
                Memorial.PlanType.FREE,
                now.atZone(clock.getZone()).plus(FREE_RETENTION).toInstant(),
                0,
                pet,
                now,
                now);
        return repository.save(memorial);
    }

    public Memorial getOwned(UUID memorialId, UUID actorId) {
        var memorial = repository.findById(memorialId)
                .orElseThrow(() -> new BusinessException("MEMORIAL_NOT_FOUND", "纪念空间不存在", 404));
        if (!actorId.equals(memorial.ownerId())) {
            throw new BusinessException("PERMISSION_DENIED", "无权访问该纪念空间", 403);
        }
        return memorial;
    }

    public List<Memorial> listOwned(UUID actorId) {
        if (actorId == null) {
            throw new BusinessException("AUTH_REQUIRED", "请先登录", 401);
        }
        return repository.findByOwnerId(actorId, 100);
    }

    public Memorial updateOwned(UpdateMemorialCommand command) {
        validate(command);
        var existing = getOwned(command.memorialId(), command.ownerId());
        if (existing.status() == Memorial.Status.DELETED
                || existing.status() == Memorial.Status.DELETION_PENDING
                || existing.status() == Memorial.Status.READ_ONLY) {
            throw new BusinessException("MEMORIAL_NOT_EDITABLE", "当前纪念空间不可编辑", 409);
        }
        var pet = new Memorial.PetProfile(
                command.name().trim(),
                command.species().trim().toUpperCase(Locale.ROOT),
                trimToNull(command.breed()),
                trimToNull(command.sex()),
                command.birthDate(),
                command.deathDate(),
                trimToNull(command.epitaph()));
        return repository.update(new Memorial(
                existing.id(),
                existing.ownerId(),
                existing.sourceType(),
                existing.status(),
                existing.privacyLevel(),
                existing.planType(),
                existing.retentionUntil(),
                existing.version() + 1,
                pet,
                existing.createdAt(),
                clock.instant()));
    }

    private static void validate(CreateMemorialCommand command) {
        if (command.ownerId() == null) {
            throw new BusinessException("AUTH_REQUIRED", "请先登录", 401);
        }
        if (command.name() == null || command.name().isBlank() || command.name().length() > 80) {
            throw new BusinessException("VALIDATION_FAILED", "宠物名字不能为空且不能超过80个字符", 422);
        }
        if (command.species() == null || command.species().isBlank() || command.species().length() > 40) {
            throw new BusinessException("VALIDATION_FAILED", "宠物类型不能为空且不能超过40个字符", 422);
        }
        if (command.birthDate() != null && command.deathDate() != null
                && command.birthDate().isAfter(command.deathDate())) {
            throw new BusinessException("VALIDATION_FAILED", "出生日期不能晚于离世日期", 422);
        }
    }

    private static void validate(UpdateMemorialCommand command) {
        if (command.ownerId() == null) {
            throw new BusinessException("AUTH_REQUIRED", "请先登录", 401);
        }
        if (command.memorialId() == null) {
            throw new BusinessException("VALIDATION_FAILED", "纪念空间ID不能为空", 422);
        }
        if (command.name() == null || command.name().isBlank() || command.name().length() > 80) {
            throw new BusinessException("VALIDATION_FAILED", "宠物名字不能为空且不能超过80个字符", 422);
        }
        if (command.species() == null || command.species().isBlank() || command.species().length() > 40) {
            throw new BusinessException("VALIDATION_FAILED", "宠物类型不能为空且不能超过40个字符", 422);
        }
        if (command.birthDate() != null && command.deathDate() != null
                && command.birthDate().isAfter(command.deathDate())) {
            throw new BusinessException("VALIDATION_FAILED", "出生日期不能晚于离世日期", 422);
        }
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
