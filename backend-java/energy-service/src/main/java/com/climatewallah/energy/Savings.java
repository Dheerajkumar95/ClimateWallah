package com.climatewallah.energy;

import java.math.*;
import java.util.*;
import org.bson.Document;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

final class Savings {
    private static void check(boolean valid) {
        if (!valid) throw new ResponseStatusException(BAD_REQUEST);
    }

    private static BigDecimal number(Map<String,?> data,String key) {
        var raw=data.get(key);
        check(raw instanceof Number || raw instanceof String);
        try {
            var n=new BigDecimal(raw.toString().strip());
            check(n.scale()>=-20 && n.scale()<=30 && n.precision()<=40);
            check(n.signum()>=0 || key.equals("source_rate") || key.equals("target_rate"));
            return n;
        } catch (NumberFormatException e) { throw new ResponseStatusException(BAD_REQUEST); }
    }

    private static double money(BigDecimal value) { return value.setScale(2,RoundingMode.HALF_EVEN).doubleValue(); }

    static Document calculate(String kind,Map<String,?> x) {
        var result=new Document("status","scenario_only");
        switch (kind) {
            case "tod" -> {
                var shifted=number(x,"shift_units");
                check(shifted.compareTo(number(x,"source_units"))<=0);
                var diff=number(x,"source_rate").subtract(number(x,"target_rate"));
                var saved=shifted.multiply(diff);
                return result.append("shift_units",shifted.doubleValue()).append("rate_difference",money(diff))
                        .append("monthly_saving_inr",money(saved)).append("annualized_saving_inr",money(saved.multiply(BigDecimal.valueOf(12))));
            }
            case "open_access" -> {
                var units=number(x,"delivered_kwh");
                check(units.signum()>0);
                var grid=units.multiply(number(x,"avoided_grid_rate"));
                var total=BigDecimal.ZERO;
                for (var key : List.of("supplier_cost","network_cost","cross_subsidy_cost","other_cost"))
                    total=total.add(number(x,key));
                return result.append("avoided_grid_cost_inr",money(grid)).append("open_access_cost_inr",money(total))
                        .append("effective_oa_rate",total.divide(units,2,RoundingMode.HALF_EVEN).doubleValue())
                        .append("period_saving_inr",money(grid.subtract(total)));
            }
            case "equipment" -> {
                var qty=number(x,"quantity");
                check(qty.signum()>0 && qty.stripTrailingZeros().scale()<=0);
                var units=qty.multiply(number(x,"old_annual_kwh").subtract(number(x,"new_annual_kwh")));
                var saved=units.multiply(number(x,"marginal_rate"));
                var cost=number(x,"investment");
                return result.append("annual_kwh_saving",units.doubleValue()).append("annual_saving_inr",money(saved))
                        .append("simple_payback_years",saved.signum()>0
                                ? money(new BigDecimal(cost.divide(saved,MathContext.DECIMAL128).doubleValue())) : null);
            }
            default -> throw new ResponseStatusException(BAD_REQUEST);
        }
    }

    static Document demand(Map<String,?> x,List<String> expected,List<Document> bills,List<Document> rules) {
        check(expected!=null && expected.size()==12 && new HashSet<>(expected).size()==12);
        var history=new HashMap<String,Document>();
        for (var bill : bills) {
            String month=bill.getString("month");
            if (!Boolean.TRUE.equals(bill.get("confirmed")) || !expected.contains(month)) continue;
            var data=bill.get("data",Document.class);
            check(data!=null && month.equals(data.get("month")) && history.put(month,data)==null);
        }
        var selected=history.get(x.get("month"));
        check(history.size()==12 && selected!=null);
        for (String key : List.of("account","provider","tariff","demand_unit"))
            check(selected.get(key) instanceof String text && !text.isBlank());
        var peak=BigDecimal.ZERO;
        for (var data : history.values()) {
            check(selected.get("account").equals(data.get("account")) && selected.get("demand_unit").equals(data.get("demand_unit")));
            peak=peak.max(number(data,"recorded_demand"));
        }
        var proposed=number(x,"proposed_contract");
        check(proposed.compareTo(peak)>0);
        var matches=matches(selected,rules);
        check(matches.size()==1);
        var rule=matches.getFirst();
        check(!Boolean.TRUE.equals(rule.get("historical_required")));
        var floor=number(rule,"floor");
        check(floor.compareTo(BigDecimal.ONE)<=0);
        var rate=number(rule,"rate");
        var min=number(selected,"recorded_demand").max(rule.containsKey("absolute_floor") ? number(rule,"absolute_floor") : BigDecimal.ZERO);
        double old=number(selected,"contract_demand").multiply(floor).max(min).multiply(rate).doubleValue();
        double next=proposed.multiply(floor).max(min).multiply(rate).doubleValue();
        return new Document("status","scenario_only").append("observed_peak",peak.doubleValue())
                .append("existing_monthly_demand_cost_inr",old).append("proposed_monthly_demand_cost_inr",next)
                .append("monthly_saving_inr",money(new BigDecimal(old-next))).append("source",rule.get("source"));
    }

    private static List<Document> matches(Document selected,List<Document> rules) {
        for (String key:List.of("provider","tariff","month","demand_unit"))
            if (!(selected.get(key) instanceof String value) || value.isBlank()) return List.of();
        String month=selected.getString("month");
        return rules.stream().filter(r -> Boolean.TRUE.equals(r.get("approved"))
                && selected.getString("provider").strip().equalsIgnoreCase(r.getString("provider"))
                && selected.getString("tariff").strip().equalsIgnoreCase(r.getString("tariff"))
                && selected.get("demand_unit").equals(r.get("unit"))
                && month.compareTo(r.getString("start"))>=0 && month.compareTo(r.getString("end"))<=0).toList();

    }

    static Document verification(Document data,List<Document> rules) {
        var result=new Document("status","unverified");
        var candidates=matches(data,rules);
        if (candidates.size()!=1) return result.append("reason","No unique approved matching tariff version");
        var rule=candidates.getFirst();
        if (Boolean.TRUE.equals(rule.get("historical_required")))
            return result.append("reason","Historical demand formula requires further evidence").append("source",rule.get("source"));
        try {
            var floor=number(rule,"floor");
            check(floor.compareTo(BigDecimal.ONE)<=0);
            var absolute=rule.containsKey("absolute_floor")?number(rule,"absolute_floor"):BigDecimal.ZERO;
            var expected=number(data,"contract_demand").multiply(floor).max(number(data,"recorded_demand"))
                    .max(absolute).multiply(number(rule,"rate")).doubleValue();
            double delta=money(new BigDecimal(number(data,"demand_charge").doubleValue()-expected));
            return result.append("status",Math.abs(delta)<=1?"matched":"review").append("expected",expected)
                    .append("difference",delta).append("source",rule.get("source")).append("rule_id",rule.get("id"));
        } catch (ResponseStatusException invalid) { return result.append("reason","Missing demand data"); }
    }

}
