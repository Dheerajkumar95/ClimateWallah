package com.climatewallah.catalog;

import com.mongodb.client.MongoDatabase;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.xml.stream.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("content-preview & rehearsal")
@RequestMapping("/api")
final class Discovery {
    private final MongoDatabase db;
    private final String origin;

    Discovery(MongoDatabase db,@Value("${FRONTEND_URL:}") String origin) {
        this.db=db;
        this.origin=origin.strip().replaceFirst("/+$","");
    }

    @GetMapping(value="/robots.txt",produces="text/plain;charset=UTF-8")
    String robots() {
        return "User-agent: *\nAllow: /\nDisallow: /admin\nSitemap: "+origin+"/api/sitemap.xml\n";
    }

    @GetMapping(value="/sitemap.xml",produces="application/xml;charset=UTF-8")
    String sitemap() throws XMLStreamException {
        var paths=new ArrayList<>(List.of("","/about","/services","/projects","/team","/blog","/contact"));
        for (String key:List.of("services","projects","blog_posts")) {
            boolean services="services".equals(key);
            var filter=services?new Document("active",true):new Document("status","published");
            var prefix=key.equals("blog_posts")?"/blog/":"/"+key+"/";
            try (var cursor=db.getCollection(key).find(filter).projection(new Document("slug",1)).limit(services?100:500).iterator()) {
                while (cursor.hasNext()) if (cursor.next().get("slug") instanceof String slug && !slug.isBlank()
                        && !slug.equals(".") && !slug.equals(".."))
                    paths.add(prefix+URLEncoder.encode(slug,StandardCharsets.UTF_8).replace("+","%20"));
            }
        }
        var text=new StringWriter();
        var xml=XMLOutputFactory.newFactory().createXMLStreamWriter(text);
        xml.writeStartDocument("UTF-8","1.0");
        xml.writeStartElement("urlset");
        xml.writeDefaultNamespace("http://www.sitemaps.org/schemas/sitemap/0.9");
        for (String path:paths) {
            xml.writeStartElement("url");
            xml.writeStartElement("loc");
            xml.writeCharacters(origin+path);
            xml.writeEndElement();
            xml.writeEndElement();
        }
        xml.writeEndElement();
        xml.writeEndDocument();
        xml.close();
        return text.toString();
    }
}
