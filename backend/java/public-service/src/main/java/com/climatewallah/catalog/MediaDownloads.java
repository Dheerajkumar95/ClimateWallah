package com.climatewallah.catalog;

import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("content-preview & rehearsal")
@RequestMapping("/api")
final class MediaDownloads {
    private final PublicMedia media;
    MediaDownloads(PublicMedia media) { this.media=media; }

    @GetMapping("/uploads/images/{filename}")
    ResponseEntity<byte[]> imageFile(@PathVariable String filename) { return media.serve("images",filename); }
    @GetMapping("/uploads/documents/{filename}")
    ResponseEntity<byte[]> documentFile(@PathVariable String filename) { return media.serve("documents",filename); }
    @GetMapping("/uploads/payment/{filename}")
    ResponseEntity<byte[]> paymentFile(@PathVariable String filename) { return media.serve("payment",filename); }

}
