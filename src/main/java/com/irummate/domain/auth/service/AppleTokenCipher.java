package com.irummate.domain.auth.service;

import com.irummate.global.config.AppleProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

@Component
@RequiredArgsConstructor
public class AppleTokenCipher {
    private final AppleProperties properties;
    private final SecureRandom random = new SecureRandom();

    public String encrypt(String token) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, iv);
            byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + encrypted.length)
                    .put(iv).put(encrypted).array());
        } catch (Exception e) {
            throw new IllegalStateException("Apple token encryption failed");
        }
    }

    public String decrypt(String encrypted) {
        try {
            ByteBuffer data = ByteBuffer.wrap(Base64.getDecoder().decode(encrypted));
            byte[] iv = new byte[12];
            data.get(iv);
            byte[] ciphertext = new byte[data.remaining()];
            data.get(ciphertext);
            return new String(cipher(Cipher.DECRYPT_MODE, iv).doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Apple token decryption failed");
        }
    }

    private Cipher cipher(int mode, byte[] iv) throws Exception {
        byte[] key = Base64.getDecoder().decode(properties.getTokenEncryptionKey());
        if (key.length != 32) throw new IllegalStateException("Apple encryption key must be 32 bytes");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        return cipher;
    }
}
