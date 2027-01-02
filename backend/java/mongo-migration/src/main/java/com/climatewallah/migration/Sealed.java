package com.climatewallah.migration;

import com.mongodb.client.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.BiConsumer;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.bson.Document;

/**
 * Payout details are sealed by Python with Fernet, and by the payments service with AES-256-GCM bound to the account.
 * Values are opened and sealed again in memory. Nothing readable is printed or stored. Gateway keys are not converted:
 * an administrator enters them again, so that a rehearsal never holds a live key.
 */
final class Sealed {
    private final byte[] old, next;

    Sealed(String legacyKey, String payKey) {
        old = legacyKey == null ? new byte[0] : Base64.getUrlDecoder().decode(legacyKey.strip());
        next = payKey == null ? new byte[0] : Base64.getDecoder().decode(payKey.strip());
        if (old.length != 32 || next.length != 32) throw new IllegalArgumentException("Two 32 byte keys required");
    }

    byte[] open(String token) throws GeneralSecurityException {
        byte[] raw;
        try { raw = Base64.getUrlDecoder().decode(token); }
        catch (IllegalArgumentException e) { throw new GeneralSecurityException("Not a sealed value"); }
        if (raw.length < 73 || raw[0] != (byte) 0x80) throw new GeneralSecurityException("Not a sealed value");
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(old, 0, 16, "HmacSHA256"));
        mac.update(raw, 0, raw.length - 32);
        if (!MessageDigest.isEqual(mac.doFinal(), Arrays.copyOfRange(raw, raw.length - 32, raw.length)))
            throw new GeneralSecurityException("Another key or a changed value");
        var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(old, 16, 16, "AES"), new IvParameterSpec(raw, 9, 16));
        return cipher.doFinal(raw, 25, raw.length - 57);
    }

    String seal(String context, byte[] value) throws GeneralSecurityException {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        return Base64.getEncoder().encodeToString(iv) + "." + Base64.getEncoder().encodeToString(crypt(Cipher.ENCRYPT_MODE, context, value, iv));
    }

    private byte[] crypt(int mode, String context, byte[] value, byte[] iv) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(next, "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(value);
    }

    String convert(String context, String token) throws GeneralSecurityException {
        byte[] value = open(token);
        try {
            if (Document.parse(new String(value, StandardCharsets.UTF_8)).isEmpty()) throw new GeneralSecurityException("Empty value");
            String sealed = seal(context, value);
            var part = sealed.split("[.]");
            byte[] again = crypt(Cipher.DECRYPT_MODE, context, Base64.getDecoder().decode(part[1]), Base64.getDecoder().decode(part[0]));
            if (!Arrays.equals(value, again)) throw new GeneralSecurityException("Conversion differs");
            return sealed;
        } catch (org.bson.json.JsonParseException e) {
            throw new GeneralSecurityException("Unreadable value");
        } finally {
            Arrays.fill(value, (byte) 0);
        }
    }

    /** The way back: opens a value of the payments service and seals it with the key of FastAPI. */
    String back(String context, String sealed) throws GeneralSecurityException {
        byte[] value;
        try {
            var part = sealed.split("[.]", 2);
            value = crypt(Cipher.DECRYPT_MODE, context, Base64.getDecoder().decode(part[1]), Base64.getDecoder().decode(part[0]));
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) { throw new GeneralSecurityException("Not a sealed value"); }
        try {
            byte[] iv = new byte[16];
            new SecureRandom().nextBytes(iv);
            var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(old, 16, 16, "AES"), new IvParameterSpec(iv));
            byte[] body = cipher.doFinal(value);
            var token = ByteBuffer.allocate(25 + body.length + 32);
            token.put((byte) 0x80).putLong(java.time.Instant.now().getEpochSecond()).put(iv).put(body);
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(old, 0, 16, "HmacSHA256"));
            mac.update(token.array(), 0, 25 + body.length);
            return Base64.getUrlEncoder().encodeToString(token.put(mac.doFinal()).array());
        } finally {
            Arrays.fill(value, (byte) 0);
        }
    }

    /** Opens every value. With a target it also stores the converted ones, as account identifier and sealed text only. */
    Reconcile.Finding profiles(MongoDatabase source, MongoDatabase target) {
        BiConsumer<String, String> store = (id, value) -> {};
        if (target != null) {
            if (target.listCollectionNames().first() != null) throw new IllegalStateException("Unexpected stage contents");
            store = (id, value) -> target.getCollection("payout_profiles").insertOne(new Document("_id", id).append("encrypted", value));
        }
        long total = 0, problems = 0;
        for (var user : source.getCollection("users").find(new Document("payout_profile.encrypted", new Document("$type", "string")))
                .projection(new Document("id", 1).append("payout_profile.encrypted", 1))) {
            total++;
            try {
                if (!(user.get("id") instanceof String id) || id.isBlank()) throw new GeneralSecurityException("No account");
                store.accept(id, convert("profile:" + id, user.get("payout_profile", Document.class).getString("encrypted")));
            } catch (GeneralSecurityException unreadable) {
                problems++;
            }
        }
        return new Reconcile.Finding("SEALED_PROFILE", "users.payout_profile", total, problems);
    }
}
