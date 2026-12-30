package com.climatewallah.energy;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class EnergyInputTest {
    @Test void periodBounds() {
        assertEquals(12,EnergyInput.months("2026-03").size());
        for (var start : List.of("1899-01","2026-13","9999-01","2026-1"))
            assertThrows(ResponseStatusException.class,()->EnergyInput.months(start));
    }

    @Test void validation() {
        assertThrows(ResponseStatusException.class,()->EnergyInput.action(Map.of("title","LED","deadline","2025-02-29")));
        assertThrows(ResponseStatusException.class,()->EnergyInput.status(Map.of("status","fake"),null));
        assertThrows(ResponseStatusException.class,()->EnergyInput.asset(Map.of("equipment","Fan","tag","F","stars",6)));
        assertThrows(ResponseStatusException.class,()->EnergyInput.building(Map.of("name","HQ","city","NY","area","NaN"),false));
        assertEquals("proposed",EnergyInput.action(Map.of("title","LED")).getString("status"));
    }
}
