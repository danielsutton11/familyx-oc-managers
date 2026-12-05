package com.dsuttz.ocmanager.service;

import com.dsuttz.ocmanager.AppProperties;
import com.dsuttz.ocmanager.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;

/** Stores secrets (the Torn catalogue key) encrypted with AES-256-GCM. The key lives only in SECRET_ENC_KEY. */
@Service
public class SecretService {
    public static final String CATALOGUE_KEY = "torn_catalogue_key";
    private final JdbcTemplate db;
    private final String encKeyB64;
    private final SecureRandom random = new SecureRandom();

    public SecretService(JdbcTemplate db, AppProperties props) {
        this.db = db;
        this.encKeyB64 = props.secretEncKey();
    }

    private SecretKeySpec key() {
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(encKeyB64 == null ? "" : encKeyB64.trim());
        } catch (IllegalArgumentException e) {
            raw = new byte[0];
        }
        if (raw.length != 32) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "secret_key_missing", "SECRET_ENC_KEY must be base64 of 32 bytes");
        }
        return new SecretKeySpec(raw, "AES");
    }

    public void put(String name, String value) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
            db.update("""
                    INSERT INTO service_secret (name, ciphertext, iv, updated_at) VALUES (?, ?, ?, now())
                    ON CONFLICT (name) DO UPDATE SET ciphertext = EXCLUDED.ciphertext, iv = EXCLUDED.iv, updated_at = now()
                    """, name, ct, iv);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Could not encrypt secret");
        }
    }

    /** Returns the decrypted value, or null if it was never set. */
    public String get(String name) {
        List<byte[][]> rows = db.query("SELECT ciphertext, iv FROM service_secret WHERE name = ?",
                (rs, i) -> new byte[][]{rs.getBytes(1), rs.getBytes(2)}, name);
        if (rows.isEmpty()) return null;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, rows.get(0)[1]));
            c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(rows.get(0)[0]), StandardCharsets.UTF_8);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Could not decrypt secret (was SECRET_ENC_KEY changed?)");
        }
    }
}
