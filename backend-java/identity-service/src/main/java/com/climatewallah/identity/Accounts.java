package com.climatewallah.identity;

import com.mongodb.client.*;
import com.mongodb.client.model.*;
import io.micrometer.core.instrument.Metrics;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@Component
final class Accounts {
    private final MongoDatabase db;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(12);
    private final String dummy = passwords.encode(Tokens.random());
    private final Clock clock;

    /** Failed logins of one address in 15 minutes, over all accounts. An office can share one address, so this is well above the limit for one account. */
    private final int addressFailures;
    /** One check uses a processor for a good part of a second. The rest of the service keeps running while others wait. */
    private final Semaphore checks;

    Accounts(MongoDatabase db, Clock clock, @Value("${cw.identity.address-failures:60}") int addressFailures,
             @Value("${cw.identity.password-checks:0}") int checks) {
        if (addressFailures < 1 || checks < 0) throw new IllegalArgumentException("Invalid login limits");
        this.db = db;
        this.clock = clock;
        this.addressFailures = addressFailures;
        this.checks = new Semaphore(checks == 0 ? Math.max(1, Runtime.getRuntime().availableProcessors()) : checks, true);
    }

    private Document user(String id) {
        return db.getCollection("users").find(or(eq("email", id), eq("public_id", id.toUpperCase(Locale.ROOT)))).first();
    }

    private static boolean valid(Document a, String role) {
        return a != null && a.getBoolean("active", true) && a.getString("id") != null
                && a.getString("password_hash") != null && ("admin".equals(role)
                || (Set.of("client", "reviewer", "auditor").contains(role) && role.equals(a.getString("role"))));
    }

    Document login(String identifier, String password, String ip, boolean adminOnly) {
        String id = identifier.strip().toLowerCase(Locale.ROOT);
        String key = Tokens.digest(ip + "|" + id);
        var attempts = db.getCollection("login_attempts");
        Date now = Date.from(clock.instant());
        attempts.deleteOne(and(eq("_id", key), lte("expires", now)));
        var attempt = attempts.findOneAndUpdate(eq("_id", key),
                combine(inc("count", 1), setOnInsert("expires", Date.from(now.toInstant().plusSeconds(900)))),
                new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
        if (attempt.getInteger("count") > 5) throw limited("account");
        String source = "failures:" + Tokens.digest(ip);
        var failures = attempts.find(and(eq("_id", source), gt("expires", now))).first();
        if (failures != null && failures.getInteger("count") >= addressFailures) throw limited("address");
        var admin = db.getCollection("admins").find(or(eq("login_id", id), eq("email", id))).first();
        var account = adminOnly ? null : user(id);
        boolean adminMatch, userMatch;
        enter();
        try {
            adminMatch = passwords.matches(password, admin == null ? dummy : admin.getString("password_hash"));
            userMatch = passwords.matches(password, account == null ? dummy : account.getString("password_hash"));
        } finally { checks.release(); }
        if (adminMatch && valid(admin, "admin")) {
            account = admin.append("role", "admin");
        } else if (adminOnly || !userMatch || account == null || "admin".equals(account.get("role"))
                || !valid(account, account.getString("role"))) {
            attempts.deleteOne(and(eq("_id", source), lte("expires", now)));
            attempts.updateOne(eq("_id", source), combine(inc("count", 1),
                    setOnInsert("expires", Date.from(now.toInstant().plusSeconds(900)))), new UpdateOptions().upsert(true));
            Metrics.counter("cw.logins", "result", "refused").increment();
            throw new ResponseStatusException(UNAUTHORIZED, "Invalid credentials");
        }
        attempts.deleteOne(eq("_id", key));
        Metrics.counter("cw.logins", "result", "accepted").increment();
        return account;
    }

    private static ResponseStatusException limited(String rule) {
        Metrics.counter("cw.logins", "result", "limited by " + rule).increment();
        return new ResponseStatusException(TOO_MANY_REQUESTS);
    }

    private void enter() {
        try {
            if (checks.tryAcquire(10, TimeUnit.SECONDS)) return;
        } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
        throw new ResponseStatusException(SERVICE_UNAVAILABLE);
    }

    Document current(Document session) {
        String role = session.getString("role");
        var account = db.getCollection("admin".equals(role) ? "admins" : "users")
                .find(eq("id", session.getString("uid"))).first();
        if (!valid(account, role) || !Tokens.digest(account.getString("password_hash")).equals(session.get("credential"))) {
            db.getCollection("auth_sessions").deleteOne(eq("_id", session.get("_id")));
            throw new ResponseStatusException(UNAUTHORIZED);
        }
        return account.append("role", role);
    }

    private static final String NO_REQUEST = "Invalid or expired verification request.", EXPIRED = "Code expired. Please request a new one.",
            TRIES = "Too many verification attempts. Please try again later.";

    private static ResponseStatusException reject(org.springframework.http.HttpStatus status, String reason) {
        return new ResponseStatusException(status, reason);
    }

    /** The forms show this text, so it names the rule that the password breaks. */
    static void strong(String password,int min) {
        if (password==null || password.length()<min || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72
                || !password.matches("(?=.*[a-z])(?=.*[A-Z])(?=.*[0-9]).+"))
            throw reject(UNPROCESSABLE_ENTITY,"Password must be at least "+min+" characters with upper, lower and numeric characters.");
    }

    void reset(String identifier, String otp, String password) {
        var account = user(identifier.strip().toLowerCase(Locale.ROOT));
        if (account == null || !Set.of("client","reviewer","auditor").contains(account.getString("role"))) {
            throw reject(BAD_REQUEST, NO_REQUEST);
        }
        var pending = db.getCollection("pending_password_resets");
        String uid = account.getString("id");
        var row = pending.find(eq("user_id", uid)).first();
        if (row == null) throw reject(BAD_REQUEST, NO_REQUEST);
        if (!Instant.parse(row.getString("expires_at")).isAfter(clock.instant())) throw reject(GONE, EXPIRED);
        var challenge = pending.findOneAndUpdate(and(eq("_id", row.get("_id")), eq("user_id", uid), lt("attempts", 5)), inc("attempts", 1));
        if (challenge == null) throw reject(TOO_MANY_REQUESTS, TRIES);
        if (!passwords.matches(otp, challenge.getString("otp_hash"))) {
            int left = 4 - challenge.getInteger("attempts", 0);
            if (left <= 0) throw reject(TOO_MANY_REQUESTS, TRIES);
            throw reject(BAD_REQUEST, "Invalid code. " + left + " attempt(s) left.");
        }
        if (!Instant.parse(challenge.getString("expires_at")).isAfter(clock.instant())) throw reject(GONE, EXPIRED);
        var consumed = pending.findOneAndDelete(and(eq("_id", challenge.get("_id")),
                eq("otp_hash", challenge.getString("otp_hash")), eq("user_id", uid)));
        if (consumed == null) throw reject(BAD_REQUEST, NO_REQUEST);
        var result = db.getCollection("users").updateOne(and(eq("id", uid),
                eq("password_hash", account.getString("password_hash"))), combine(set("password_hash", passwords.encode(password)),
                set("email_verified", true), set("updated_at", clock.instant().toString())));
        if (result.getModifiedCount() != 1) throw new ResponseStatusException(CONFLICT);
        db.getCollection("auth_sessions").deleteMany(and(eq("uid", uid), eq("role", account.getString("role"))));
    }

    void changeAdminPassword(Document admin,String current,String replacement) {
        if (!"admin".equals(admin.get("role"))) throw new ResponseStatusException(FORBIDDEN);
        String old = admin.getString("password_hash");
        if (current.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72 || !passwords.matches(current,old))
            throw new ResponseStatusException(BAD_REQUEST);
        var updated = db.getCollection("admins").updateOne(and(eq("_id",admin.get("_id")),eq("password_hash",old)),
                combine(set("password_hash",passwords.encode(replacement)),set("updated_at",clock.instant().toString())));
        if (updated.getMatchedCount()==0) throw new ResponseStatusException(CONFLICT);
        db.getCollection("auth_sessions").deleteMany(and(eq("role","admin"),eq("uid",admin.get("id")),
                eq("credential",Tokens.digest(old))));
    }

}
