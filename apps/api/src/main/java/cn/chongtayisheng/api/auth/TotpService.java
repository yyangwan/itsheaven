package cn.chongtayisheng.api.auth;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

@Service
public class TotpService {
    private static final long STEP_SECONDS = 30;
    private static final char[] BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public TotpService(Clock clock) {
        this.clock = clock;
    }

    public String newSecret() {
        var bytes = new byte[20];
        random.nextBytes(bytes);
        return base32Encode(bytes);
    }

    public boolean verify(String secret, String code) {
        if (secret == null || code == null || !code.matches("\\d{6}")) {
            return false;
        }
        var counter = clock.instant().getEpochSecond() / STEP_SECONDS;
        return code.equals(generate(secret, counter - 1))
                || code.equals(generate(secret, counter))
                || code.equals(generate(secret, counter + 1));
    }

    String generate(String secret, long counter) {
        try {
            var key = base32Decode(secret);
            var mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            var hash = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(counter).array());
            var offset = hash[hash.length - 1] & 0x0f;
            var binary = ((hash[offset] & 0x7f) << 24)
                    | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8)
                    | (hash[offset + 3] & 0xff);
            return String.format("%06d", binary % 1_000_000);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not generate TOTP", exception);
        }
    }

    private static String base32Encode(byte[] bytes) {
        var output = new StringBuilder((bytes.length * 8 + 4) / 5);
        var buffer = 0;
        var bitsLeft = 0;
        for (var value : bytes) {
            buffer = (buffer << 8) | (value & 0xff);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                output.append(BASE32[(buffer >> (bitsLeft - 5)) & 0x1f]);
                bitsLeft -= 5;
            }
        }
        if (bitsLeft > 0) {
            output.append(BASE32[(buffer << (5 - bitsLeft)) & 0x1f]);
        }
        return output.toString();
    }

    private static byte[] base32Decode(String value) {
        var normalized = value.replace("=", "").replace(" ", "").toUpperCase(Locale.ROOT);
        var output = new byte[normalized.length() * 5 / 8];
        var buffer = 0;
        var bitsLeft = 0;
        var index = 0;
        for (var character : normalized.toCharArray()) {
            var decoded = character >= 'A' && character <= 'Z'
                    ? character - 'A'
                    : character >= '2' && character <= '7' ? character - '2' + 26 : -1;
            if (decoded < 0) {
                throw new IllegalArgumentException("Invalid base32 character");
            }
            buffer = (buffer << 5) | decoded;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                output[index++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xff);
                bitsLeft -= 8;
            }
        }
        return output;
    }
}
