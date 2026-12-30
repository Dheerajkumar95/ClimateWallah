package com.climatewallah.catalog;

import jakarta.servlet.http.*;
import java.util.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("content-preview & rehearsal")
@RequestMapping("/api/admin")
final class ContentAdmin {
    static final Set<String> COLLECTIONS = Set.of("services","projects","team_members","blog_posts","industries",
            "methodology_steps","resources","partners","events","certification_rules","assessment_questions");
    private final ContentStore store;
    private final ContentGuard guard;

    ContentAdmin(ContentStore store, ContentGuard guard) {
        this.store = store;
        this.guard = guard;
    }

    @ModelAttribute
    void authorize(HttpServletRequest request, HttpServletResponse response) {
        request.setAttribute("cw.editor",guard.authorize(request,response));
    }

    private static String editor(HttpServletRequest request) {
        return Objects.requireNonNull((String) request.getAttribute("cw.editor"));
    }

    @GetMapping("/{coll:services|projects|team_members|blog_posts|industries|methodology_steps|resources|partners|events|certification_rules|assessment_questions}")
    List<Document> list(@PathVariable String coll, @RequestParam(required=false) String search) {
        return store.list(coll,search);
    }

    @GetMapping("/{coll:services|projects|team_members|blog_posts|industries|methodology_steps|resources|partners|events|certification_rules|assessment_questions}/{item_id}")
    Document get(@PathVariable String coll, @PathVariable String item_id) {
        return store.get(coll,item_id);
    }

    @PostMapping("/{coll:services|projects|team_members|blog_posts|industries|methodology_steps|resources|partners|events|certification_rules|assessment_questions}")
    Document create(@PathVariable String coll, @RequestBody Map<String,Object> input,
                    HttpServletRequest request) {
        return store.save(coll,null,input,editor(request));
    }

    @PutMapping("/{coll:services|projects|team_members|blog_posts|industries|methodology_steps|resources|partners|events|certification_rules|assessment_questions}/{item_id}")
    Document update(@PathVariable String coll, @PathVariable String item_id, @RequestBody Map<String,Object> input,
                    HttpServletRequest request) {
        return store.save(coll,item_id,input,editor(request));
    }

    @DeleteMapping("/{coll:services|projects|team_members|blog_posts|industries|methodology_steps|resources|partners|events|certification_rules|assessment_questions}/{item_id}")
    Map<String,String> delete(@PathVariable String coll, @PathVariable String item_id) {
        store.delete(coll,item_id);
        return Map.of("message","Deleted");
    }

    record Order(List<String> ids) {}

    @PatchMapping("/{coll}/reorder/apply")
    Map<String,String> reorder(@PathVariable String coll, @RequestBody Order input) {
        if (!COLLECTIONS.contains(coll)) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST);
        store.reorder(coll,input.ids());
        return Map.of("message","Reordered");
    }

    @GetMapping("/{coll:website_settings|homepage|about|seo_settings}")
    Document singleton(@PathVariable String coll) {
        return store.get(coll,ContentStore.SINGLE.get(coll));
    }

    @PutMapping("/{coll:website_settings|homepage|about|seo_settings}")
    Document replace(@PathVariable String coll, @RequestBody Map<String,Object> input, HttpServletRequest request) {
        return store.save(coll,ContentStore.SINGLE.get(coll),input,editor(request));
    }
}
