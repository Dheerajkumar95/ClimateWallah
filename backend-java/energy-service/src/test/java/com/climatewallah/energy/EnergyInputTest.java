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

    @Test void rendersOnlyRequestedPages() throws Exception {
        var out=new java.io.ByteArrayOutputStream();
        try (var pdf=new org.apache.pdfbox.pdmodel.PDDocument()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            pdf.save(out);
        }
        assertEquals(1,RoomFiles.render(out.toByteArray(),"file.pdf",1).get("pages"));
        assertThrows(ResponseStatusException.class,()->RoomFiles.render(out.toByteArray(),"file.pdf",2));
    }


    @Test void normalizationKeepsUnknownSeparateFromZero() {
        var data=BillData.normalize(Map.of("kwh","0","tod",List.of(Map.of("adjustment","-1.25"))));
        assertEquals(0.0,data.get("kwh"));
        assertNull(data.get("kvah"));
        assertThrows(ResponseStatusException.class,()->BillData.normalize(Map.of("pf",1.5)));
        assertThrows(ResponseStatusException.class,()->BillData.normalize(Map.of("tod",List.of(Map.of("units",-2)))));
        assertThrows(ResponseStatusException.class,()->BillData.normalize(Map.of("demand_unit","kWh")));
        assertThrows(ResponseStatusException.class,()->BillData.normalize(Map.of("payable","Infinity")));
    }

}
