package com.climatewallah.energy;

import java.util.*;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class SavingsTest {
    @Test void pythonOptimizationExamples() {
        var tod=Savings.calculate("tod",Map.of("source_units",100,"shift_units",33,"source_rate",8.755,"target_rate",4.25));
        assertEquals(148.66,tod.get("monthly_saving_inr"));
        assertEquals(1783.98,tod.get("annualized_saving_inr"));
        assertEquals(4.5,tod.get("rate_difference"));
        var oa=Savings.calculate("open_access",Map.of("delivered_kwh",100,"avoided_grid_rate",8,
                "supplier_cost",400,"network_cost",50,"cross_subsidy_cost",20,"other_cost",10));
        assertEquals(320.0,oa.get("period_saving_inr"));
        assertEquals(4.8,oa.get("effective_oa_rate"));
        var equipment=Savings.calculate("equipment",Map.of("quantity",2,"old_annual_kwh",1000,"new_annual_kwh",400,
                "marginal_rate",8,"investment",18000));
        assertEquals(9600.0,equipment.get("annual_saving_inr"));
        assertEquals(1.88,equipment.get("simple_payback_years"));
    }

    @Test void rejectsInvalidScenarios() {
        assertThrows(ResponseStatusException.class,()->Savings.calculate("tod",Map.of("source_units",20,"shift_units",21)));
        assertThrows(ResponseStatusException.class,()->Savings.calculate("equipment",Map.of("quantity",1.25)));
        assertThrows(ResponseStatusException.class,()->Savings.calculate("open_access",Map.of("delivered_kwh","0")));
        assertThrows(ResponseStatusException.class,()->Savings.calculate("equipment",Map.of("quantity","1e9000")));
    }

    @Test void demandNeedsUniqueRuleAndComparableConfirmedYear() {
        var months=EnergyInput.months("2025-01");
        var bills=new ArrayList<Document>();
        for (var month : months) {
            var data=new Document("month",month).append("provider","Grid").append("tariff","A").append("account","abc")
                    .append("demand_unit","kW").append("recorded_demand",60).append("contract_demand",100);
            bills.add(new Document("month",month).append("confirmed",true).append("data",data));
        }
        var rule=new Document("provider","grid").append("tariff","A").append("approved",true).append("unit","kW")
                .append("start","2025-01").append("end","2025-12").append("floor",0.9).append("rate",200);
        var x=Map.of("month","2025-01","proposed_contract",80);
        assertEquals(3600.0,Savings.demand(x,months,bills,List.of(rule)).get("monthly_saving_inr"));
        assertThrows(ResponseStatusException.class,()->Savings.demand(x,months,bills,List.of(rule,rule)));
        assertThrows(ResponseStatusException.class,()->Savings.demand(x,months,bills.subList(0,11),List.of(rule)));
        bills.getLast().get("data",Document.class).put("account","other");
        assertThrows(ResponseStatusException.class,()->Savings.demand(x,months,bills,List.of(rule)));
        bills.set(11,bills.getFirst());
        assertThrows(ResponseStatusException.class,()->Savings.demand(x,months,bills,List.of(rule)));
    }
}
