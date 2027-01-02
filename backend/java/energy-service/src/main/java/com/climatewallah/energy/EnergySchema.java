package com.climatewallah.energy;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.stereotype.Component;

@Component
@Profile("energy-preview")
final class EnergySchema {
    private final String json;
    private final List<Document> sections;
    private final Map<String,Document> definitions=new LinkedHashMap<>();

    Document definition(String key) { return definitions.get(key); }

    EnergySchema() throws IOException {
        try (var raw=new ClassPathResource("energy-schema.gz.b64").getInputStream();
             var gzip=new GZIPInputStream(Base64.getMimeDecoder().wrap(raw))) {
            json=current(new String(gzip.readAllBytes(),StandardCharsets.UTF_8),Year.now().getValue());
        }
        for (var section:Document.parse(json).getList("sections",Document.class))
            definitions.put(section.getString("id"),section);
        sections=definitions.values().stream()
                .map(s -> new Document("id",s.get("id")).append("title",s.get("title"))).toList();
    }

    /** The resource holds the latest year of the day it was made. FastAPI allows ten years from the current one. */
    static String current(String schema,int year) {
        return schema.replaceAll("(\"min\":1800,\"max\":)[0-9]{4}","$1"+"%04d".formatted(year+10));
    }

    List<Document> sections() { return sections; }
    ResponseEntity<String> schema() { return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(json); }

    ResponseEntity<ClassPathResource> workbook() {
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=\"Building_Simulation_Data_Collection_Template.xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(new ClassPathResource("template.xlsx"));
    }
}
