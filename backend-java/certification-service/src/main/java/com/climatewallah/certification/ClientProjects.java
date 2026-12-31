package com.climatewallah.certification;

import com.climatewallah.platform.web.Mongo;
import com.mongodb.client.*;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Projections.*;
import static org.springframework.http.HttpStatus.*;

@Configuration(proxyBeanMethods=false)
@Profile("project-preview")
class ProjectPreviewStore {
    @Bean(destroyMethod="close")
    MongoClient projectClient(@Value("${cw.projects.uri}") String uri) {
        return Mongo.open(uri);
    }

    @Bean
    MongoDatabase projectDatabase(MongoClient client, @Value("${cw.projects.database}") String name) {
        if (!name.matches("cw_cert_(stage|preview)_[a-z0-9_]{1,24}"))
            throw new IllegalArgumentException("Isolated project database required");
        return client.getDatabase(name);
    }
}

@RestController
@Profile("project-preview")
final class ClientProjects {
    private final MongoCollection<Document> projects;
    private final URI identity;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final JsonMapper JSON = new JsonMapper();
    /** Projects of one read in lists, which hold a template of up to several hundred kilobytes each. */
    static final int BATCH = 50;
    private static final List<String> SUMMARY = List.of("id","name","project_type","reporting_year",
            "reviewer_id","created_at","updated_at","submitted_at","review_payment");

    ClientProjects(MongoDatabase db, @Value("${cw.projects.identity-port:18081}") int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid identity port");
        projects = db.getCollection("certification_projects");
        identity = URI.create("http://127.0.0.1:" + port + "/api/auth/me");
    }

    private String clientId(String token) {
        if (token == null || token.length() > 4096 || !token.matches("[a-zA-Z0-9_.-]+"))
            throw new ResponseStatusException(UNAUTHORIZED);
        var request = HttpRequest.newBuilder(identity).timeout(Duration.ofSeconds(3))
                .header("Authorization","Bearer " + token).GET().build();
        try {
            var result = client.send(request,HttpResponse.BodyHandlers.ofString());
            if (result.statusCode() == 401) throw new ResponseStatusException(UNAUTHORIZED);
            if (result.statusCode() != 200) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            var user = JSON.readTree(result.body());
            if (!"client".equals(user.path("role").asString("")))
                throw new ResponseStatusException(FORBIDDEN);
            var id = user.path("id");
            if (!id.isString() || id.asString().isBlank()) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            return id.asString();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        } catch (IOException | tools.jackson.core.JacksonException failure) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        }
    }

    @GetMapping("/api/client/projects")
    List<Document> list(@CookieValue(value="access_token",required=false) String token, HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        String owner = clientId(token);
        var fields = fields(excludeId(), include(SUMMARY), include("status","certification_type","occupancy_type",
                "location.city","building_info.built_up_area","building_info.built_up_unit","building_info.site_area",
                "responses","template_snapshot.under_configuration","template_snapshot.total_max",
                "template_snapshot.thresholds","template_snapshot.categories.id","template_snapshot.categories.max_points",
                "template_snapshot.categories.criteria.id","template_snapshot.categories.criteria.mandatory",
                "template_snapshot.categories.criteria.max_points"));
        return projects.find(and(eq("client_id",owner),ne("status","deleted")))
                .projection(fields).sort(new Document("created_at",-1).append("_id",-1))
                .limit(500).batchSize(BATCH).maxTime(3,TimeUnit.SECONDS).map(ClientProjects::summary).into(new ArrayList<>());
    }

    private static final Map<String,AssessmentRules.Template> LEGACY = legacyTemplates();

    private static Map<String,AssessmentRules.Template> legacyTemplates() {
        try (var input = ClientProjects.class.getResourceAsStream("/legacy-scores.json")) {
            var data = Document.parse(new String(Objects.requireNonNull(input).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8));
            var templates = new HashMap<String,AssessmentRules.Template>();
            data.forEach((key,value) -> templates.put(key, AssessmentRules.Template.of((Document)value)));
            return Map.copyOf(templates);
        } catch (IOException failure) {
            throw new IllegalStateException("Missing legacy scoring data", failure);
        }
    }

    static Document summary(Document project) {
        var template = project.get("template_snapshot",Document.class);
        String occupancy = "tenant".equals(project.get("occupancy_type")) ? "tenant" : "owner";
        var selected = template == null || template.isEmpty()
                ? LEGACY.get(project.getString("project_type") + "/" + occupancy)
                : AssessmentRules.Template.of(template);
        var answers = new HashMap<String,Map<String,Object>>();
        project.get("responses",new Document()).forEach((key,value) -> {
            if (value instanceof Document answer) answers.put(key,answer);
        });
        var score = AssessmentRules.calculate(new AssessmentRules.Request(
                selected,answers,"claimed_points",Map.of()));
        var row = new Document();
        for (var field : SUMMARY) row.put(field, project.get(field));
        var building = project.get("building_info",new Document());
        return row.append("status",project.getOrDefault("status","draft"))
                .append("certification_type",project.getOrDefault("certification_type","IGBC"))
                .append("occupancy_type",project.getOrDefault("occupancy_type","owner"))
                .append("city",project.get("location",new Document()).get("city"))
                .append("built_up_area",building.get("built_up_area"))
                .append("built_up_unit",building.getOrDefault("built_up_unit","sq.m"))
                .append("site_area",building.get("site_area"))
                .append("claimed_total",score.claimed_total()).append("total_max",selected == null ? null : score.total_max())
                .append("band",score.band()).append("under_configuration",score.under_configuration());
    }
}
