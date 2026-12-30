package com.climatewallah.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/auth")
final class AdminSessionController {
    private final LoginService shared;
    private final Sessions sessions;
    private final Accounts accounts;

    AdminSessionController(LoginService shared, Sessions sessions, Accounts accounts) {
        this.shared = shared;
        this.sessions = sessions;
        this.accounts = accounts;
    }

    @ModelAttribute
    void headers(HttpServletResponse response, HttpServletRequest request) {
        shared.headers(response, request);
    }

    @PostMapping(value="/login", consumes="application/json")
    Map<String,Object> login(@Valid @RequestBody LoginService.Login input,
                             HttpServletRequest request, HttpServletResponse response) throws Exception {
        return shared.authenticate(input, request, response, true);
    }

    @GetMapping("/me")
    Map<String,Object> me(HttpServletResponse response, HttpServletRequest request) {
        var account = accounts.current(sessions.access(request,response));
        if (!"admin".equals(account.getString("role"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return shared.profile(account);
    }

    @PostMapping("/logout")
    Map<String,Boolean> logout(HttpServletRequest request, HttpServletResponse response) {
        sessions.logout(request, response, true);
        return Map.of("ok", true);
    }
}
