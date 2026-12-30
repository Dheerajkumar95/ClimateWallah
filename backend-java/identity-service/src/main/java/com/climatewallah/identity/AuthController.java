package com.climatewallah.identity;

import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.bson.Document;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@RestController
@RequestMapping("/api/auth")
final class AuthController {
    private final Accounts accounts;
    private final Sessions sessions;
    private final Permissions permissions;

    AuthController(Accounts accounts, Sessions sessions, Permissions permissions) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.permissions = permissions;
    }

    record Login(@NotBlank @Size(max=254) String identifier, @NotBlank @Size(max=72) String password) {}
    record Reset(@NotBlank @Size(max=254) String identifier, @NotBlank @Pattern(regexp="[0-9]{6}") String otp,
                 @NotBlank @Size(min=8,max=72) @Pattern(regexp="(?=.*[a-z])(?=.*[A-Z])(?=.*[0-9]).+") String new_password,
                 @NotBlank @Size(max=72) String confirm_password) {}

    @ModelAttribute
    void headers(HttpServletResponse resp, HttpServletRequest request) {
        resp.setHeader("Cache-Control", "private, no-store");
        if ("cross-site".equals(request.getHeader("Sec-Fetch-Site"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private Map<String,Object> profile(Document account) {
        Map<String,Object> result = new HashMap<>();
        for (var key : List.of("id","role","name","email","public_id","phone","organization","is_demo",
                "auditor_status","reviewer_status","requires_subscription")) {
            if (account.containsKey(key)) result.put(key, account.get(key));
        }
        if ("admin".equals(account.get("role"))) {
            result.put("super_admin", permissions.root(account));
            result.put("delegated", account.getBoolean("delegated", false));
            result.put("permissions", account.get("permissions", new Document()));
        }
        return result;
    }

    @PostMapping(value="/login", consumes="application/json")
    Map<String,Object> login(@Valid @RequestBody Login input, HttpServletRequest req, HttpServletResponse resp) throws Exception {
        if (input.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var account = accounts.login(input.identifier(), input.password(), req.getRemoteAddr());
        sessions.start(account, resp);
        return profile(account);
    }

    @GetMapping("/me")
    Map<String,Object> me(HttpServletRequest req) {
        return profile(accounts.current(sessions.access(req)));
    }

    @GetMapping("/csrf")
    Map<String,String> csrf(HttpServletRequest req, HttpServletResponse resp) {
        return sessions.csrf(req, resp, false);
    }

    @GetMapping("/refresh-csrf")
    Map<String,String> recovery(HttpServletRequest req, HttpServletResponse resp) {
        return sessions.csrf(req, resp, true);
    }

    @PostMapping("/refresh")
    Map<String,Long> refresh(@RequestParam(defaultValue="false") boolean active,
                           HttpServletRequest req, HttpServletResponse resp) throws Exception {
        return sessions.renew(req, resp, active);
    }

    @PostMapping("/logout")
    Map<String,Boolean> logout(HttpServletRequest req, HttpServletResponse resp) {
        sessions.logout(req, resp);
        return Map.of("ok", true);
    }

    @PostMapping(value="/password/reset", consumes="application/json")
    Map<String,Boolean> reset(@Valid @RequestBody Reset input) {
        if (!input.new_password().equals(input.confirm_password())
                || input.new_password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        accounts.reset(input.identifier(), input.otp(), input.new_password());
        return Map.of("ok", true);
    }
}
