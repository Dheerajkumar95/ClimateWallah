package com.climatewallah.certification;

import java.util.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import jakarta.servlet.http.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;
import static com.mongodb.client.model.Filters.*;
import static com.climatewallah.certification.Checklist.*;
import static com.climatewallah.certification.ProjectStore.*;
import com.climatewallah.certification.ProjectStore.Actor;

@RestController
@Profile("project-preview")
@RequestMapping("/api")
final class RoomAdvice {
    private final ProjectStore store;

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }
    private final ProjectFiles files;
    private final int port;
    private final String token;
    // The Python worker accepts HTTP/1.1. An upgrade offer makes production uvicorn drop the request body.
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
    RoomAdvice(ProjectStore store,ProjectFiles files,@Value("${CW_AI_BRIDGE_PORT:18912}") int port,@Value("${CW_AI_BRIDGE_TOKEN:}") String token){
        this.store=store;this.files=files;this.port=port;this.token=token;
    }
    private Document ask(Document input){
        require(token.length()>=32,SERVICE_UNAVAILABLE);
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/internal/v1/certification"))
                .timeout(Duration.ofSeconds(65)).header("Authorization","Bearer "+token).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(input.toJson())).build();
        try{
            var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var stream=response.body()){
                var bytes=stream.readNBytes(65537);
                require(response.statusCode()==200&&bytes.length<=65536,SERVICE_UNAVAILABLE);
                return Document.parse(new String(bytes,java.nio.charset.StandardCharsets.UTF_8));
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(java.io.IOException|RuntimeException e){throw new ResponseStatusException(SERVICE_UNAVAILABLE);}
        throw new ResponseStatusException(SERVICE_UNAVAILABLE);
    }
    @PostMapping("/collaboration/{pid}/copilot")
    Document copilot(@PathVariable String pid,@RequestAttribute("actor") Actor a,@RequestBody Document b){
        var r=Room.open(store,pid,a);
        require(yes(b,"consent")&&r.member()==null,FORBIDDEN,"Owner, reviewer or admin consent required.");
        require(!yes(r.p(),"is_demo")&&a.batch().isBlank(),FORBIDDEN);
        var report=RoomViews.report(r.p());
        var result=ask(new Document("consent",true).append("question",text(b,"question",4,500)).append("points",report.get("points"))
                .append("missing",report.getList("missing",String.class).size()).append("gaps",report.getList("gaps",String.class).size()));
        require(result.get("answer") instanceof String s&&!s.isBlank()&&s.length()<=2400,SERVICE_UNAVAILABLE);
        return pick(result,"answer");
    }
    @PostMapping("/collaboration/{pid}/v1/evidence/{fid}/screen")
    Document screen(@PathVariable String pid,@PathVariable String fid,@RequestAttribute("actor") Actor a,@RequestBody Document b){
        var r=Room.open(store,pid,a);var p=r.p();
        require(r.owner()&&yes(b,"consent")&&!yes(p,"is_demo")&&a.batch().isBlank(),FORBIDDEN);
        for(var entry:criteria(p).entrySet())for(var f:rows(doc(p,"evidence"),entry.getKey()))if(fid.equals(f.get("id"))){
            byte[] bytes=files.read(p,f);
            require(bytes.length<=5242880,org.springframework.http.HttpStatus.valueOf(413));
            var name=f.getString("filename");
            require(name.matches("(?i).+[.](pdf|png|jpg|jpeg)"),UNPROCESSABLE_ENTITY);
            ProjectFiles.inspect(name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT),bytes);
            var result=ask(pick(f,"stage document").append("consent",true).append("criterion",entry.getValue().get("name"))
                    .append("content",Base64.getEncoder().encodeToString(bytes)));
            require(result.get("summary") instanceof String s&&!s.isBlank()&&s.length()<=900,SERVICE_UNAVAILABLE);
            for(var k:List.of("observations","gaps"))require(result.get(k) instanceof List<?> l&&l.size()<=6&&
                    l.stream().allMatch(v->v instanceof String x&&x.length()<=500),SERVICE_UNAVAILABLE);
            return pick(result,"summary observations gaps");
        }
        throw new ResponseStatusException(NOT_FOUND);
    }
}
