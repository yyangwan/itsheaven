package cn.chongtayisheng.memorial.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record Memorial(
        UUID id,
        UUID ownerId,
        SourceType sourceType,
        Status status,
        PrivacyLevel privacyLevel,
        PlanType planType,
        Instant retentionUntil,
        int version,
        PetProfile pet,
        Instant createdAt,
        Instant updatedAt) {

    public enum SourceType { SELF, ORG }
    public enum Status { DRAFT, ACTIVE, READ_ONLY, RESTRICTED, DELETION_PENDING, DELETED }
    public enum PrivacyLevel { PRIVATE, LINK }
    public enum PlanType { FREE, DIGITAL, NFC_CARD, NFC_FRAME }

    public record PetProfile(
            String name,
            String species,
            String breed,
            String sex,
            LocalDate birthDate,
            LocalDate deathDate,
            String epitaph) {
    }
}

