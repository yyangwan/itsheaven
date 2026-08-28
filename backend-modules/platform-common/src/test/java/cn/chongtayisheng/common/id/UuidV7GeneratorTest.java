package cn.chongtayisheng.common.id;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class UuidV7GeneratorTest {
    @Test
    void createsVersionSevenRfc4122Ids() {
        var generator = new UuidV7Generator(
                Clock.fixed(Instant.parse("2026-08-25T00:00:00Z"), ZoneOffset.UTC),
                new SecureRandom());

        var first = generator.next();
        var second = generator.next();

        assertEquals(7, first.version());
        assertEquals(2, first.variant());
        assertNotEquals(first, second);
    }
}

