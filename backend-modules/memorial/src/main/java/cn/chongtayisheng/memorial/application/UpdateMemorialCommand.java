package cn.chongtayisheng.memorial.application;

import java.time.LocalDate;
import java.util.UUID;

public record UpdateMemorialCommand(
        UUID memorialId,
        UUID ownerId,
        String name,
        String species,
        String breed,
        String sex,
        LocalDate birthDate,
        LocalDate deathDate,
        String epitaph) {
}
