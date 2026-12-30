package com.climatewallah.certification;

import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("rehearsal")
final class FilingRules {
    private static final List<String> AFTER_FILING = List.of("Under review","Clarification requested","Declined");
    private static final Map<String,List<String>> NEXT = Map.of(
            "Ready",List.of("Filed"), "Filed",AFTER_FILING, "Under review",List.of("Clarification requested","Declined"),
            "Clarification requested", List.of("Response filed","Declined"), "Response filed",AFTER_FILING,
            "Declined",List.of("Filed"), "Verified",List.of());

    record Event(String status, String reference, LocalDate occurred, String note, String actor, Instant at) {}
    record Update(List<Event> events, Boolean verified, int expected_revision, String status, String reference,
                  LocalDate occurred, String note, String actor) {}

    @PostMapping("/internal/assessment/filing")
    Event next(@RequestBody Update input) {
        Event last = input.events().isEmpty() ? null : input.events().getLast();
        String current = Boolean.TRUE.equals(input.verified()) ? "Verified" : last == null ? "Ready" : last.status();
        if (input.expected_revision()!=input.events().size() || input.status()==null
                || !NEXT.getOrDefault(current,List.of()).contains(input.status()))
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        String ref = Objects.toString(input.reference(),"").strip();
        String note = Objects.toString(input.note(),"").strip();
        Instant now = Instant.now();
        if (ref.isBlank() || ref.length()>100 || note.length()>1000 || input.occurred()==null
                || (!"Filed".equals(input.status()) && !ref.equals(last.reference()))
                || input.occurred().isAfter(now.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate())
                || (last!=null && input.occurred().isBefore(last.occurred()))
                || (List.of("Clarification requested","Response filed","Declined").contains(input.status()) && note.isBlank()))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        return new Event(input.status(),ref,input.occurred(),note,Objects.requireNonNullElse(input.actor(),"Administrator"),now);
    }
}
