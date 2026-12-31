package com.climatewallah.identity;

import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@RestController
@RequestMapping("/api/auth")
final class AuthController {
    private final Accounts accounts;
    private final Sessions sessions;
    private final LoginService shared;

    AuthController(Accounts accounts, Sessions sessions, LoginService shared) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.shared = shared;
    }

    record Reset(@NotBlank @Size(max=254) String identifier, @NotBlank @Pattern(regexp="[0-9]{6}") String otp,
                 @NotBlank @Size(min=8,max=72) @Pattern(regexp="(?=.*[a-z])(?=.*[A-Z])(?=.*[0-9]).+") String new_password,
                 @NotBlank @Size(max=72) String confirm_password) {}

    @ModelAttribute
    void headers(HttpServletResponse resp, HttpServletRequest request) {
        shared.headers(resp, request);
    }

    @PostMapping(value="/login", consumes="application/json")
    Map<String,Object> login(@Valid @RequestBody LoginService.Login input, HttpServletRequest req, HttpServletResponse resp) throws Exception {
        return shared.authenticate(input, req, resp, false);
    }

    @GetMapping("/me")
    Map<String,Object> me(HttpServletResponse response, HttpServletRequest req) {
        return shared.profile(accounts.current(sessions.access(req,response)));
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
    Map<String,String> logout(HttpServletRequest req, HttpServletResponse resp) {
        sessions.logout(req, resp);
        return Map.of("message", "Logged out");
    }

    @PostMapping(value="/password/reset", consumes="application/json")
    Map<String,String> reset(@Valid @RequestBody Reset input) {
        if (!input.new_password().equals(input.confirm_password())
                || input.new_password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        accounts.reset(input.identifier(), input.otp(), input.new_password());
        return Map.of("message", "Password reset successfully. You can now sign in.");
    }
}
