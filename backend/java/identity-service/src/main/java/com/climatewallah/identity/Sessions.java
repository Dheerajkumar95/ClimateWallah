package com.climatewallah.identity;

import com.mongodb.client.*;
import com.mongodb.client.model.*;
import jakarta.servlet.http.*;
import org.bson.Document;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@Component
final class Sessions {
    private final MongoCollection<Document> sessions;
    private final Accounts accounts;
    private final Tokens tokens;
    private final Clock clock;

    Sessions(MongoDatabase db, Accounts accounts, Tokens tokens, Clock clock) {
        sessions = db.getCollection("auth_sessions");
        this.accounts = accounts;
        this.tokens = tokens;
        this.clock = clock;
    }

    private static String cookie(HttpServletRequest req, String key) {
        if (req.getCookies() != null) {
            for (Cookie c : req.getCookies()) if (key.equals(c.getName())) return c.getValue();
        }
        return "";
    }

    private static void setCookie(HttpServletResponse resp, String name, String value, long seconds) {
        resp.addHeader("Set-Cookie", ResponseCookie.from(name, value).secure(true)
                .httpOnly(!name.equals("csrf_token")).sameSite("Lax").maxAge(seconds)
                .path(name.equals("cw_refresh") ? "/api" : "/").build().toString());
    }

    static void check(Document s, HttpServletRequest req) {
        String expected = s.getString("csrf");
        if (!expected.equals(cookie(req,"csrf_token")) || !expected.equals(req.getHeader("X-CSRF-Token"))) {
            throw new ResponseStatusException(FORBIDDEN,"Invalid CSRF token");
        }
    }

    private Map<String, Long> issue(HttpServletResponse resp, Document s, String refresh, Instant now) throws Exception {
        Instant expiry = s.getDate("expires").toInstant();
        long ttl = expiry.getEpochSecond() - now.getEpochSecond();
        if (ttl < 1) throw new ResponseStatusException(UNAUTHORIZED);
        long seconds = Math.min(ttl, 900);
        Instant until = now.plusSeconds(seconds);
        setCookie(resp, "access_token", tokens.issue(s, now, until), seconds);
        if (refresh != null) setCookie(resp, "cw_refresh", s.getString("_id") + "." + refresh, ttl);
        setCookie(resp, "csrf_token", s.getString("csrf"), ttl);
        return Map.of("access_until", until.getEpochSecond(), "expires_at", expiry.getEpochSecond());
    }

    void start(Document account, HttpServletResponse resp) throws Exception {
        String secret = Tokens.random();
        Instant now = clock.instant();
        var s = new Document("_id", Tokens.random()).append("uid", account.getString("id"))
                .append("role", account.getString("role")).append("csrf", Tokens.random())
                .append("credential", Tokens.digest(account.getString("password_hash")))
                .append("refresh", Tokens.digest(secret)).append("expires", Date.from(now.plus(Duration.ofDays(7))));
        sessions.insertOne(s);
        issue(resp, s, secret, now);
    }

    Document access(HttpServletRequest req) {
        return access(req, null);
    }

    Document access(HttpServletRequest req, HttpServletResponse response) {
        var now = clock.instant();
        String raw = cookie(req, "access_token");
        String header = req.getHeader("Authorization");
        if (raw.isEmpty() && header != null && header.startsWith("Bearer ")) raw = header.substring(7);
        var claims = tokens.verify(raw, now);
        if (claims == null) throw new ResponseStatusException(UNAUTHORIZED);
        var s = sessions.find(and(eq("_id", claims.getClaim("sid")), eq("uid", claims.getSubject()),
                eq("role", claims.getClaim("role")), gt("expires", Date.from(now)))).first();
        if (s == null) throw new ResponseStatusException(UNAUTHORIZED);
        if (response != null) {
            response.setHeader("X-Idle-Until", Long.toString(s.getDate("expires").toInstant().getEpochSecond()));
            response.setHeader("X-Access-Until", Long.toString(claims.getExpirationTime().toInstant().getEpochSecond()));
        }
        return s;
    }

    private Document refreshSession(String id, String digest, Instant now) {
        var s = sessions.find(and(eq("_id", id), gt("expires", Date.from(now)), or(eq("refresh", digest),
                and(eq("previous", digest), gt("grace", Date.from(now)))))).first();
        if (s == null) throw new ResponseStatusException(UNAUTHORIZED);
        return s;
    }

    private String[] parts(HttpServletRequest req) {
        String[] parts = cookie(req,"cw_refresh").split("[.]", 2);
        if (parts.length != 2 || parts[1].isBlank()) throw new ResponseStatusException(UNAUTHORIZED, "Session expired");
        return new String[]{parts[0], Tokens.digest(parts[1])};
    }

    Map<String,Long> renew(HttpServletRequest req, HttpServletResponse resp, boolean active) throws Exception {
        var now = clock.instant();
        var p = parts(req);
        var s = refreshSession(p[0], p[1], now);
        check(s, req);
        accounts.current(s);
        String secret = null;
        if (p[1].equals(s.get("refresh"))) {
            secret = Tokens.random();
            var patch = combine(set("previous", p[1]), set("grace", Date.from(now.plusSeconds(30))),
                    set("refresh", Tokens.digest(secret)));
            if (active) patch = combine(patch, max("expires", Date.from(now.plus(Duration.ofDays(7)))));
            s = sessions.findOneAndUpdate(and(eq("_id", p[0]), eq("refresh", p[1]), gt("expires", Date.from(now))),
                    patch, new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
            if (s == null) {
                s = refreshSession(p[0], p[1], clock.instant());
                secret = null;
            }
        }
        return issue(resp, s, secret, now);
    }

    Map<String,String> csrf(HttpServletRequest req, HttpServletResponse resp, boolean refresh) {
        Document s;
        if (refresh) {
            var p = parts(req);
            s = refreshSession(p[0], p[1], clock.instant());
        } else s = access(req);
        accounts.current(s);
        setCookie(resp, "csrf_token", s.getString("csrf"), Duration.between(clock.instant(), s.getDate("expires").toInstant()).toSeconds());
        return Map.of("csrf_token", s.getString("csrf"));
    }

    void logout(HttpServletRequest req, HttpServletResponse resp) {
        logout(req, resp, false);
    }

    void logout(HttpServletRequest req, HttpServletResponse resp, boolean adminOnly) {
        Document s;
        try {
            var p = parts(req);
            s = refreshSession(p[0], p[1], clock.instant());
        } catch (ResponseStatusException invalid) {
            s = access(req);
        }
        if (adminOnly && !"admin".equals(s.getString("role"))) throw new ResponseStatusException(FORBIDDEN);
        check(s, req);
        sessions.deleteOne(eq("_id", s.get("_id")));
        for (String name : List.of("access_token", "cw_refresh", "csrf_token")) setCookie(resp, name, "", 0);
    }
}
