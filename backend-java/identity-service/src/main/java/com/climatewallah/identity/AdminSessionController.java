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

    record Change(String current_password,String new_password,String confirm_password) {}

    @PostMapping(value="/change-password", consumes="application/json")
    Map<String,String> change(@RequestBody Change body,HttpServletRequest request) {
        var session = sessions.access(request);
        Sessions.check(session,request);
        var account = accounts.current(session);
        if (!"admin".equals(account.get("role"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String next = body.new_password();
        if (body.current_password()==null || next==null || next.length()<8 || next.length()>72
                || next.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72
                || !next.matches("(?=.*[A-Z])(?=.*[a-z])(?=.*[0-9]).+"))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY);
        if (!next.equals(body.confirm_password())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        accounts.changeAdminPassword(account,body.current_password(),next);
        return Map.of("message","Password changed successfully");
    }

}
