package com.climatewallah.collaboration;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("rehearsal")
@RequestMapping("/internal/room")
final class RoomRules {
    private static final Map<String,String> CHANNEL = Map.of("Message","send_chat","Meeting","meetings",
            "Action","actions","Inspection","inspections");
    private static final Set<String> LOCKED = Set.of("forwarded","certified","rejected");
    record Item(String status, String kind, String body, String due, Set<String> rights, Boolean attachment,
                Boolean current_done, Boolean done) {
        Item {
            attachment=Boolean.TRUE.equals(attachment);
            current_done=Boolean.TRUE.equals(current_done);
        }
    }

    private static Instant schedule(String value, boolean legacy) {
        if (value!=null) {
            try { return OffsetDateTime.parse(value).toInstant(); }
            catch (DateTimeParseException ignored) {
                if (legacy) {
                    try { return LocalDateTime.parse(value).atZone(ZoneId.of("Asia/Kolkata")).toInstant(); }
                    catch (DateTimeParseException invalid) { /* reject below */ }
                }
            }
        }
        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
    }

    private static void check(Item item) {
        if (item.status()==null || LOCKED.contains(item.status()) || item.rights()==null || item.kind()==null
                || !CHANNEL.containsKey(item.kind()) || !item.rights().contains(CHANNEL.get(item.kind())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @PostMapping("/prepare")
    Map<String,String> prepare(@RequestBody Item item) {
        check(item);
        var body = Objects.toString(item.body(),"");
        var due = Objects.toString(item.due(),"");
        if (item.attachment() && !item.rights().contains("upload")) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if ((body.isBlank() && !item.attachment()) || body.length()>4000 || due.length()>40)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        if ("Message".equals(item.kind())) due="";
        if ("Meeting".equals(item.kind()) || !due.isEmpty()) due=schedule(due,false).toString();
        return Map.of("kind",item.kind(),"due",due,"body",body.strip());
    }

    @PostMapping("/resolve")
    Map<String,Boolean> resolve(@RequestBody Item item) {
        check(item);
        if ("Message".equals(item.kind())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (item.done()==null) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        if (item.current_done().equals(item.done()) || (item.done() && "Meeting".equals(item.kind())
                && schedule(item.due(),true).isAfter(Instant.now())))
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        return Map.of("done",item.done());
    }
}
