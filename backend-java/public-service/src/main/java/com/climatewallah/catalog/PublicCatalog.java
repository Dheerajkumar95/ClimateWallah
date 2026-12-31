package com.climatewallah.catalog;

import com.mongodb.client.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static com.mongodb.client.model.Filters.*;

@Configuration(proxyBeanMethods=false)
@Profile("rehearsal")
class CatalogStore {
    @Bean(destroyMethod="close")
    MongoClient catalogClient(@Value("${cw.catalog.uri}") String uri) {
        return com.climatewallah.platform.web.Mongo.open(uri);
    }

    @Bean
    MongoDatabase catalogDatabase(MongoClient client, @Value("${cw.catalog.database}") String name) {
        if (!name.matches("cw_public_(stage|preview)_[a-z0-9_]{1,24}"))
            throw new IllegalArgumentException("Use a disposable staging database");
        return client.getDatabase(name);
    }
}

@RestController
@Profile("rehearsal")
@RequestMapping("/api/public")
final class PublicCatalog {
    private final MongoDatabase db;
    private final CatalogCache cache;
    PublicCatalog(MongoDatabase db, CatalogCache cache) { this.db=db; this.cache=cache; }

    private FindIterable<Document> find(String name, Bson query) {
        return db.getCollection(name).find(query).projection(new Document("_id",0).append("created_by",0).append("updated_by",0)).maxTime(3,TimeUnit.SECONDS);
    }

    private List<Document> active(String name) {
        return find(name,eq("active",true)).sort(new Document("display_order",1)).limit(100).into(new ArrayList<>());
    }

    private Document singleton(String collection,String id) {
        return Objects.requireNonNullElseGet(find(collection,eq("id",id)).first(),Document::new);
    }

    private Document detail(String collection,Bson query) {
        var value=find(collection,query).first();
        if (value==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return value;
    }

    @GetMapping("/services") List<Document> services() { return cache.services(() -> active("services")); }
    @GetMapping("/partners") List<Document> partners() { return active("partners"); }
    @GetMapping("/industries") List<Document> industries() { return active("industries"); }
    @GetMapping("/methodology") List<Document> methodology() { return active("methodology_steps"); }
    @GetMapping("/about") Document about() { return singleton("about","about"); }

    @GetMapping("/settings")
    Map<String,Document> settings() {
        return Map.of("settings",singleton("website_settings","settings"),"seo",singleton("seo_settings","seo"));
    }

    @GetMapping("/services/{slug}")
    Document service(@PathVariable String slug) { return detail("services",and(eq("active",true),eq("slug",slug))); }

    @GetMapping("/industries/{slug}")
    Document industry(@PathVariable String slug) { return detail("industries",and(eq("active",true),eq("slug",slug))); }

    @GetMapping("/legal/{slug}")
    Document legal(@PathVariable String slug) { return detail("legal_pages",eq("slug",slug)); }

    @GetMapping("/assessment-questions")
    List<Document> questions() {
        var rows=active("assessment_questions");
        for (var row : rows) {
            row.remove("weight");
            for (var option : row.getList("options",Document.class,List.of())) option.remove("score");
        }
        return rows;
    }

    @GetMapping("/resources")
    Map<String,Object> resources(@RequestParam(required=false) String category) {
        Bson filter=eq("status","published");
        if (category!=null && !category.isEmpty() && !category.equals("All")) filter=and(filter,eq("category",category));
        var items=find("resources",filter).sort(new Document("display_order",1)).limit(500).into(new ArrayList<>());
        Set<String> categories=new TreeSet<>();
        find("resources",eq("status","published")).projection(new Document("_id",0).append("category",1))
                .limit(500).forEach(d -> {
                    String value=d.getString("category");
                    if (value!=null && !value.isEmpty()) categories.add(value);
                });
        return Map.of("items",items,"categories",categories);
    }

    @GetMapping("/blogs/{slug}")
    Map<String,Object> blog(@PathVariable String slug) {
        var post=detail("blog_posts",and(eq("slug",slug),eq("status","published")));
        var related=find("blog_posts",and(eq("status","published"),ne("slug",slug),eq("category",post.get("category"))))
                .limit(3).into(new ArrayList<>());
        return Map.of("post",post,"related",related);
    }

    @GetMapping("/projects/{slug}")
    Document project(@PathVariable String slug) {
        return detail("projects", and(eq("slug", slug), eq("status", "published")));
    }

    @GetMapping("/projects")
    Map<String,Object> projects(@RequestParam(required=false) String category,
                                @RequestParam(required=false) String location,
                                @RequestParam(required=false) String search,
                                @RequestParam(required=false) Boolean featured) {
        return published(true, category, location, search, featured);
    }

    @GetMapping("/blogs")
    Map<String,Object> blogs(@RequestParam(required=false) String category,
                             @RequestParam(required=false) String search,
                             @RequestParam(required=false) Boolean featured) {
        return published(false, category, null, search, featured);
    }

    private Map<String,Object> published(boolean projects, String category, String location,
                                         String search, Boolean featured) {
        String collection = projects ? "projects" : "blog_posts";
        var filters = new ArrayList<Bson>();
        filters.add(eq("status", "published"));
        if (category != null && !category.isEmpty() && !"All".equals(category)) filters.add(eq("category", category));
        if (location != null && !location.isEmpty() && !"All".equals(location)) filters.add(eq("location", location));
        if (featured != null) filters.add(eq("featured", featured));
        if (search != null && !search.isEmpty()) {
            if (search.length() > 160) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY);
            String literal = java.util.regex.Pattern.quote(search);
            filters.add(projects ? or(regex("title", literal, "i"), regex("location", literal, "i"),
                    regex("certification", literal, "i")) : or(regex("title", literal, "i"), regex("excerpt", literal, "i")));
        }
        var order = projects ? new Document("display_order", 1) : new Document("created_at", -1);
        var items = find(collection, and(filters)).sort(order).limit(500).into(new ArrayList<>());
        var categories = new TreeSet<String>();
        var locations = new TreeSet<String>();
        find(collection, eq("status","published")).projection(new Document("_id",0)
                .append("category",1).append("location",1)).limit(500).forEach(row -> {
            if (row.get("category") instanceof String c && !c.isEmpty()) categories.add(c);
            if (projects && row.get("location") instanceof String l && !l.isEmpty()) locations.add(l);
        });
        return projects ? Map.of("items",items,"categories",categories,"locations",locations)
                : Map.of("items",items,"categories",categories);
    }


    @GetMapping("/team")
    List<Document> team() {
        return find("public_staff",eq("active",true))
                .projection(new Document("_id",0).append("id",1).append("name",1).append("designation",1)
                        .append("credentials",1).append("biography",1).append("profile_image",1)
                        .append("linkedin_url",1).append("display_order",1).append("active",1)
                        .append("created_at",1).append("updated_at",1))
                .sort(new Document("display_order",1)).limit(100).into(new ArrayList<>());
    }

    @GetMapping("/events")
    Map<String,List<Document>> events() {
        var past = new ArrayList<Document>();
        var upcoming = new ArrayList<Document>();
        var now = java.time.Instant.now().toString();
        find("events",eq("active",true)).sort(new Document("event_date",-1)).limit(200)
                .forEach(event -> (Objects.toString(event.get("event_date"),"").compareTo(now)>=0
                        ? upcoming : past).add(event));
        Collections.reverse(upcoming);
        return Map.of("upcoming",upcoming,"past",past);
    }

    @GetMapping("/capability-profile")
    Document capability() { return singleton("documents","capability"); }

    @GetMapping("/home")
    Map<String,Object> home() {
        var published = eq("status","published");
        var order = new Document("display_order",1);
        var projects = find("projects",and(published,eq("featured",true))).sort(order).limit(6).into(new ArrayList<>());
        if (projects.isEmpty()) find("projects",published).sort(order).limit(6).into(projects);
        var blogs = find("blog_posts",published).sort(new Document("created_at",-1)).limit(3).into(new ArrayList<>());
        var settings = singleton("website_settings","settings");
        var result = new LinkedHashMap<String,Object>();
        result.put("home",singleton("homepage","homepage"));
        result.put("services",services());
        result.put("projects",projects);
        result.put("blogs",blogs);
        result.put("team",team());
        for (String field : List.of("credentials","credential_logos","collaborations"))
            result.put(field,settings.getOrDefault(field,List.of()));
        return result;
    }

}
