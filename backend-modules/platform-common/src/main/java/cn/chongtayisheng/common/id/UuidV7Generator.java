package cn.chongtayisheng.common.id;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;

public final class UuidV7Generator implements IdGenerator {
    private static final long TIMESTAMP_MASK = 0xFFFFFFFFFFFFL;
    private static final long RANDOM_A_MASK = 0xFFFL;
    private static final long RANDOM_B_MASK = 0x3FFFFFFFFFFFFFFFL;

    private final Clock clock;
    private final SecureRandom random;

    public UuidV7Generator() {
        this(Clock.systemUTC(), new SecureRandom());
    }

    UuidV7Generator(Clock clock, SecureRandom random) {
        this.clock = clock;
        this.random = random;
    }

    @Override
    public UUID next() {
        long timestamp = clock.millis() & TIMESTAMP_MASK;
        long randomA = random.nextLong() & RANDOM_A_MASK;
        long randomB = random.nextLong() & RANDOM_B_MASK;
        long mostSignificantBits = (timestamp << 16) | 0x7000L | randomA;
        long leastSignificantBits = 0x8000000000000000L | randomB;
        return new UUID(mostSignificantBits, leastSignificantBits);
    }
}

