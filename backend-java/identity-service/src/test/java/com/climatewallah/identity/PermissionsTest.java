package com.climatewallah.identity;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.climatewallah.identity.Permissions.*;
import static com.climatewallah.identity.Permissions.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class PermissionsTest {
    final Permissions rules = new Permissions("root");
    final Resource file = new Resource(Domain.CERTIFICATION,"p","water","doc");

    @Test void reassignmentAndRole() {
        var a = new Document("id","me").append("role","reviewer");
        assertTrue(rules.allowed(a,file,"owner","me",true,List.of(),EDIT));
        assertFalse(rules.allowed(a,file,"owner","new",true,List.of(),READ));
        assertFalse(rules.allowed(a,file,"owner","me",false,List.of(),UPLOAD));
        assertFalse(rules.allowed(a,file,"owner","me",true,List.of(),SUBMIT));
        a.put("role","auditor");
        assertFalse(rules.allowed(a,file,"owner","me",true,List.of(),READ));
        assertTrue(rules.allowed(a,new Resource(Domain.ENERGY,"p",null,null),"owner","me",false,List.of(),READ));
    }

    @Test void scopedGrants() {
        var member = new Document("role","client").append("id","m");
        var grants = List.of(new Grant("m","client",file,Set.of(READ),true,false));
        assertTrue(rules.allowed(member,file,"o",null,false,grants,READ));
        assertFalse(rules.allowed(member,file,"o",null,false,grants,DOWNLOAD));
        for (Resource other : List.of(new Resource(Domain.CERTIFICATION,"p","site","doc"),
                new Resource(Domain.CERTIFICATION,"p","water","other"),new Resource(Domain.CERTIFICATION,"q","water","doc"))) {
            assertFalse(rules.allowed(member,other,"o",null,false,grants,READ));
        }
        assertFalse(rules.allowed(member,file,"o",null,false,
                List.of(new Grant("m","client",file,Set.of(READ),true,true)),READ));
    }

    @Test void delegatedAdmin() {
        var admin = new Document("id","root").append("role","admin");
        assertTrue(rules.root(admin));
        admin.append("delegated",true).append("permissions",new Document("billing","view").append("energy","manage"))
                .append("blocked_actions",List.of("assign_audits"));
        assertFalse(rules.root(admin));
        assertFalse(rules.admin(admin,"energy","assign_audits",true));
        assertTrue(rules.admin(admin,"billing","list",false));
        assertFalse(rules.admin(admin,"billing","pay",true));
        assertFalse(rules.admin(admin,"people","list",false));
    }

    @Test void configuredIdentityTakesPrecedenceOverBootstrapLogin() {
        var bootstrap = new Document("id","first").append("role","admin").append("login_id","admin");
        assertTrue(new Permissions("","admin").root(bootstrap));
        assertFalse(new Permissions("other","admin").root(bootstrap));
        assertFalse(new Permissions("","").root(bootstrap));
        assertFalse(new Permissions("","admin").root(new Document(bootstrap).append("delegated",true)));
        assertFalse(new Permissions("","admin").root(new Document(bootstrap).append("active",false)));
        assertFalse(new Permissions("","admin").root(new Document(bootstrap).append("role","client")));
    }
}
