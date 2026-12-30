package com.climatewallah.documents;

import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("rehearsal")
final class UploadPolicy {
    private static final Set<String> CHAT=Set.of("pdf","jpg","png","jpeg","webp","docx","xlsx","csv");
    private static final Set<String> EVIDENCE=Set.of("pdf","doc","docx","xls","xlsx","csv","png","jpg","jpeg","webp","dwg","zip");

    record FileInfo(String kind, String filename, long bytes, String label, Integer existing) {
        FileInfo { existing=Objects.requireNonNullElse(existing,0); }
    }

    // Metadata preflight only. Storage still performs content inspection and authorization.
    @PostMapping("/internal/documents/preflight")
    Map<String,Object> validate(@RequestBody FileInfo input) {
        String name=Objects.toString(input.filename(),"");
        int dot=name.lastIndexOf('.');
        String ext=dot>0 ? name.substring(dot+1).toLowerCase(Locale.ROOT) : "";
        if (name.isBlank() || name.contains("/") || name.contains("\\") || input.bytes()<=0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        switch (Objects.toString(input.kind(),"")) {
            case "chat" -> {
                if (!CHAT.contains(ext) || input.bytes()>10485760)
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
            }
            case "certification" -> {
                if (!EVIDENCE.contains(ext) || input.bytes()>15L*1024*1024)
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            case "energy" -> {
                int length=Objects.toString(input.label(),"").strip().length();
                if (length<2 || length>150 || input.existing()<0)
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
                if (input.existing()>=100) throw new ResponseStatusException(HttpStatus.CONFLICT);
                if (input.bytes()>10000000) throw new ResponseStatusException(HttpStatus.valueOf(413));
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return Map.of("requires_content_check",true,"bytes",input.bytes());
    }
}
