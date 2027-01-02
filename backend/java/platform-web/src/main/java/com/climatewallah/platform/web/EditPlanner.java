package com.climatewallah.platform.web;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.bson.Document;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Asks the private Python process to turn a request in plain words into steps of {@link FileEditor}. It returns a proposal only.
 * The person sees the result and decides about saving. The provider never returns a picture or a document.
 */
public final class EditPlanner {
    private static final int LIMIT=5*1024*1024;
    private final int port;
    private final String token;
    // The Python worker accepts HTTP/1.1. An upgrade offer makes production uvicorn drop the request body.
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();

    public EditPlanner(int port,String token) {
        this.port=port;
        this.token=token;
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"AI help is not available now. You can edit with the tools.");
    }

    /** The file goes out as the person sees it now, with the unsaved steps. */
    public Document plan(String instruction,int page,FileEditor.Source current) {
        if (token.length()<32) throw unavailable();
        boolean pdf=FileEditor.pdf(current.name());
        if (pdf && current.data().length>LIMIT)
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,"AI help reads PDF files of up to 5 MB. You can edit with the tools.");
        var view=PagePreview.render(current.data(),current.name(),pdf?page:1);
        var input=new Document("consent",true).append("instruction",instruction).append("page",page).append("pages",view.get("pages"))
                .append("content",pdf?Base64.getEncoder().encodeToString(current.data()):view.get("image"));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/internal/v1/edit-plan")).timeout(Duration.ofSeconds(65))
                .header("Authorization","Bearer "+token).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(input.toJson())).build();
        try {
            var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try (var stream=response.body()) {
                var bytes=stream.readNBytes(65537);
                if (response.statusCode()!=200 || bytes.length>65536) throw unavailable();
                var plan=Document.parse(new String(bytes,StandardCharsets.UTF_8));
                if (!(plan.get("note") instanceof String note) || note.length()>600 || !(plan.get("steps") instanceof List<?> steps)
                        || steps.size()>20 || !steps.stream().allMatch(Document.class::isInstance)) throw unavailable();
                for (var step:plan.getList("steps",Document.class)) step.put("ai",true);
                return new Document("steps",steps).append("note",note);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | org.bson.json.JsonParseException broken) { throw unavailable(); }
    }
}
