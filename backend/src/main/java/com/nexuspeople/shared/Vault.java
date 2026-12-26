package com.nexuspeople.shared;

import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Cifra dados sensíveis (AES-256-GCM), gera índices cegos (HMAC) para comparação e tokens aleatórios. */
@Component
public class Vault {
    private static final String VERSION = "v1:";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKeySpec cipherKey;
    private final SecretKeySpec indexKey;

    public Vault(NexusProperties properties) {
        byte[] master = Base64.getDecoder().decode(properties.dataKey().trim());
        if (master.length != 32) throw new IllegalStateException("NEXUS_DATA_KEY deve ter 32 bytes em base64.");
        var root = new SecretKeySpec(master, "HmacSHA256");
        cipherKey = new SecretKeySpec(hmac(root, "cipher"), "AES");
        indexKey = new SecretKeySpec(hmac(root, "index"), "HmacSHA256");
    }

    /** O contexto (empresa, colaborador, campo) é autenticado: um valor copiado para outra linha não decifra. */
    public String encrypt(String plain, String context) {
        return VERSION + Base64.getEncoder().encodeToString(encrypt(plain.getBytes(StandardCharsets.UTF_8), context));
    }

    public byte[] encrypt(byte[] plain, String context) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, iv, context).doFinal(plain);
            return ByteBuffer.allocate(iv.length + sealed.length).put(iv).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public String decrypt(String stored, String context) {
        if (!stored.startsWith(VERSION)) throw new IllegalStateException("Versão de cifra desconhecida.");
        return new String(decrypt(Base64.getDecoder().decode(stored.substring(VERSION.length())), context), StandardCharsets.UTF_8);
    }

    public byte[] decrypt(byte[] all, String context) {
        try {
            byte[] iv = new byte[12];
            System.arraycopy(all, 0, iv, 0, 12);
            return cipher(Cipher.DECRYPT_MODE, iv, context).doFinal(all, 12, all.length - 12);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Não foi possível decifrar o valor. Verifique NEXUS_DATA_KEY.", e);
        }
    }

    public byte[] index(String value, String context) { return hmac(indexKey, context + "|" + value); }

    public static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private Cipher cipher(int mode, byte[] iv, String context) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, cipherKey, new GCMParameterSpec(128, iv));
        cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private static byte[] hmac(SecretKeySpec key, String value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
