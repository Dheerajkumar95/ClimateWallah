package com.climatewallah.energy;

import java.time.Year;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EnergySchemaTest {
    @Test void latestYearFollowsTheCalendar() throws Exception {
        int latest=Year.now().getValue()+10;
        var schema=new EnergySchema();
        var built=schema.definition(FormRules.PROJECT).get("cells",Document.class).get("D12",Document.class);
        assertEquals(latest,built.getInteger("max"));
        var served=Document.parse(schema.schema().getBody()).getList("sections",Document.class).getFirst();
        assertEquals(latest,served.get("cells",Document.class).get("D12",Document.class).getInteger("max"));
        assertEquals("{\"min\":1800,\"max\":2040,\"integer\":true}",EnergySchema.current("{\"min\":1800,\"max\":2036,\"integer\":true}",2030));
        assertEquals("{\"min\":0,\"max\":2036}",EnergySchema.current("{\"min\":0,\"max\":2036}",2030));
    }
}
