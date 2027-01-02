package com.climatewallah.energy;

import java.nio.charset.StandardCharsets;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FormCalculationsTest {
    @Test void compareEveryCalculatedCellAgainstLegacyExamples() throws Exception {
        var schema=new EnergySchema();
        try (var stream=getClass().getResourceAsStream("/form-parity.json")) {
            var fixtures=Document.parse(new String(stream.readAllBytes(),StandardCharsets.UTF_8));
            for (var scenario:fixtures.keySet()) {
                var sample=fixtures.get(scenario,Document.class);
                var input=sample.get("input",Document.class);
                var expected=sample.get("expected",Document.class);
                assertEquals(12,expected.size());
                for (String id:expected.keySet()) {
                    var legacy=expected.get(id,Document.class);
                    var actual=new FormCalculations(schema.definition(id),input.get(id,Document.class),
                            input.get(FormRules.PROJECT,Document.class)).calculate();
                    assertEquals(legacy.keySet(),actual.keySet(),id);
                    legacy.forEach((key,value)->{
                        String label=scenario+" "+id+" "+key;
                        if (value instanceof Number n) {
                            assertInstanceOf(Number.class,actual.get(key),label);
                            assertEquals(n.doubleValue(),((Number)actual.get(key)).doubleValue(),0.00000002,label);
                        } else assertEquals(value,actual.get(key),label);
                    });
                }
            }
        }
    }
}
