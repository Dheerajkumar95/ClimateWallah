package com.climatewallah.identity;

import com.mongodb.client.MongoDatabase;
import jakarta.servlet.http.*;
import java.util.*;
import org.bson.Document;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.set;
import static org.springframework.http.HttpStatus.*;

/** Stores the signed-in administrator's overview selection. The insights service reads the metrics. */
@RestController
@RequestMapping("/api/admin/overview")
final class OverviewCards {
    private final MongoDatabase db;
    private final Accounts accounts;
    private final Sessions sessions;
    private final LoginService shared;

    OverviewCards(MongoDatabase db,Accounts accounts,Sessions sessions,LoginService shared) {
        this.db=db;
        this.accounts=accounts;
        this.sessions=sessions;
        this.shared=shared;
    }

    @ModelAttribute
    void authorize(HttpServletRequest request,HttpServletResponse response) {
        shared.headers(response,request);
        var session=sessions.access(request);
        var account=accounts.current(session);
        if (!"admin".equals(account.get("role"))) throw new ResponseStatusException(UNAUTHORIZED);
        Sessions.check(session,request);
        request.setAttribute("account",account);
    }

    static Set<String> permitted(Document account) {
        var cards=new HashSet<String>();
        if (AdminGrants.allowed(account,"energy") || AdminGrants.allowed(account,"certification"))
            cards.addAll(List.of("total","active","pending","completed"));
        if (AdminGrants.allowed(account,"people")) cards.addAll(List.of("client","reviewer","auditor"));
        if (AdminGrants.allowed(account,"billing")) cards.add("revenue");
        return cards;
    }

    @PutMapping("/cards")
    Map<String,Object> save(@RequestAttribute("account") Document account,@RequestBody Map<String,Object> body) {
        if (!body.keySet().equals(Set.of("cards")) || !(body.get("cards") instanceof List<?> cards)
                || cards.isEmpty() || cards.size()>4 || new HashSet<>(cards).size()!=cards.size()
                || !permitted(account).containsAll(cards))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY,"Select distinct cards available to your account.");
        if (db.getCollection("admins").updateOne(eq("id",account.get("id")),set("overview_cards",cards)).getMatchedCount()==0)
            throw new ResponseStatusException(NOT_FOUND,"Administrator unavailable.");
        return Map.of("cards",cards);
    }
}
