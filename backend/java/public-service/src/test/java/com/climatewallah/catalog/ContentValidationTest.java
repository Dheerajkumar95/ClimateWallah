package com.climatewallah.catalog;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class ContentValidationTest {
    @Test void rejectNestedOperatorsAndDottedKeys() {
        for (String key : List.of("$set","a.b"," ")) {
            assertThrows(ResponseStatusException.class, () ->
                    ContentStore.validate(Map.of("items", List.of(Map.of(key,1))),0));
        }
        ContentStore.validate(Map.of("items",List.of(Map.of("title","a.b"))),0);
    }
}
