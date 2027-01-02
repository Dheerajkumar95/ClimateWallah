package com.climatewallah.catalog;

import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("rehearsal")
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class CatalogTest {
    static final String NAME="cw_public_preview_t"+UUID.randomUUID().toString().substring(0,8);
    @DynamicPropertySource static void config(DynamicPropertyRegistry props) {
        props.add("cw.catalog.database",()->NAME);
        props.add("cw.catalog.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
    }

    @LocalServerPort int port;
    @Autowired MongoDatabase db;
    final HttpClient http=HttpClient.newHttpClient();

    HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/public/"+path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @AfterEach void cleanup() {
        assertEquals(NAME,db.getName());
        db.drop();
    }

    @Test void activeOnly() throws Exception {
        db.getCollection("services").insertMany(List.of(new Document("slug","secret").append("active",false),
                new Document("slug","last").append("active",true).append("display_order",2),
                new Document("slug","first").append("active",true).append("display_order",1)));
        String list=get("services").body();
        assertTrue(list.contains("first") && list.indexOf("first")<list.indexOf("last"));
        assertFalse(list.contains("secret") || list.contains("_id"));
        assertEquals(404,get("services/secret").statusCode());
        assertEquals(200,get("services/first").statusCode());
        assertEquals("{}",get("about").body());
        for (String path : List.of("industries","partners","methodology","settings","resources"))
            assertEquals(200,get(path).statusCode());
    }

    @Test void hiddenScoringAndUnpublishedItems() throws Exception {
        db.getCollection("assessment_questions").insertOne(new Document("active",true).append("weight",7)
                .append("options",List.of(new Document("score",2).append("label","choice"))));
        String questions=get("assessment-questions").body();
        assertTrue(questions.contains("choice"));
        assertFalse(questions.contains("score") || questions.contains("weight"));
        db.getCollection("resources").insertMany(List.of(new Document("status","published").append("category","Water"),
                new Document("status","draft").append("category","Secret")));
        String body=get("resources?category=Water").body();
        assertTrue(body.contains("Water"));
        assertFalse(body.contains("Secret"));
        assertEquals(404,get("blogs/missing").statusCode());
        assertEquals(404,get("legal/missing").statusCode());
        assertEquals(404,get("industries/missing").statusCode());
    }

    @Test void publicProjectAndBlogSearch() throws Exception {
        db.getCollection("projects").insertMany(List.of(
            new Document("slug","hidden").append("status","draft").append("category","Secret"),
            new Document("slug","one").append("status","published").append("category","Office")
                    .append("featured",true).append("title","Green.A").append("location","Delhi"),
            new Document("slug","two").append("status","published").append("category","Hotel")
                    .append("featured",true).append("title","GreenBA").append("location","Pune")));
        assertEquals(404,get("projects/hidden").statusCode());
        assertEquals(200,get("projects/one").statusCode());
        var body = get("projects?featured=true&search=green.a").body();
        assertTrue(body.contains("one") && body.contains("Pune") && body.contains("Hotel"), body);
        assertFalse(body.contains("two") || body.contains("Secret") || body.contains("_id"));
        assertFalse(get("projects?location=Delhi&category=Hotel").body().contains("one"));
        db.getCollection("blog_posts").insertOne(new Document("status","published")
                .append("excerpt","Solar").append("slug","new-post").append("featured",false));
        assertTrue(get("blogs?search=solar&featured=false").body().contains("new-post"));
        assertFalse(get("blogs?featured=true").body().contains("new-post"));
    }

}
