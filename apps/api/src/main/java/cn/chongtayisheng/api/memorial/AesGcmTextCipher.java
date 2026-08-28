package cn.chongtayisheng.api.memorial;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class AesGcmTextCipher implements TextCipher {
    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom secureRandom = new SecureRandom();

    public AesGcmTextCipher(@Value("${app.security.data-encryption-key}") String encodedKey) {
        var keyBytes = Base64.getDecoder().decode(encodedKey);
        if (keyBytes.length != 32) {
            throw new IllegalArgumentException("APP_DATA_ENCRYPTION_KEY must decode to 32 bytes");
        }
        key = new SecretKeySpec(keyBytes, "AES");
    }

    @Override
    public byte[] encrypt(String value) {
        if (value == null) {
            return null;
        }
        var iv = new byte[IV_LENGTH];
        secureRandom.nextBytes(iv);
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            var encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not encrypt protected text", exception);
        }
    }

    @Override
    public String decrypt(byte[] value) {
        if (value == null) {
            return null;
        }
        try {
            var buffer = ByteBuffer.wrap(value);
            var iv = new byte[IV_LENGTH];
            buffer.get(iv);
            var encrypted = new byte[buffer.remaining()];
            buffer.get(encrypted);
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw new IllegalStateException("Could not decrypt protected text", exception);
        }
    }
}

