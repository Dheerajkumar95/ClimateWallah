package com.climatewallah.energy;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("rehearsal")
@RequestMapping("/internal/energy")
final class BillAnalysis {
    record Demand(BigDecimal contract, BigDecimal recorded, BigDecimal rate, BigDecimal floor,
                  BigDecimal historical_floor, BigDecimal absolute_floor) {}
    record Bill(boolean confirmed, Map<String,Object> data) {}
    record Audit(List<Bill> bills, List<String> expected, Double area) {}
    record Finding(String month, String type, String detail) {}
    record Report(int confirmed_bills, Set<String> missing_months, Double total_kwh, Double total_payable,
                  boolean complete, Double epi_screening, List<Finding> findings) {}

    private static void require(boolean ok) {
        if (!ok) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
    }

    @GetMapping("/months")
    List<String> months(@RequestParam String start, @RequestParam(defaultValue="12") int count) {
        require(start.matches("[0-9]{4}-(0[1-9]|1[0-2])") && count>=1 && count<=120);
        var first = YearMonth.parse(start);
        require(first.getYear()>=1900 && first.getYear()<=9998 && first.plusMonths(count-1).getYear()<=9999);
        List<String> months = new ArrayList<>();
        for (int i=0;i<count;i++) months.add(first.plusMonths(i).toString());
        return months;
    }

    @PostMapping("/demand")
    BigDecimal demand(@RequestBody Demand d) {
        var historical = Objects.requireNonNullElse(d.historical_floor(), BigDecimal.ZERO);
        var absolute = Objects.requireNonNullElse(d.absolute_floor(), BigDecimal.ZERO);
        for (var n : new BigDecimal[]{d.contract(),d.recorded(),d.rate(),d.floor(),historical,absolute})
            require(n!=null && n.signum()>=0 && Math.abs((long)n.scale())<1000);
        require(d.floor().compareTo(BigDecimal.ONE)<=0);
        return d.contract().multiply(d.floor()).max(d.recorded()).max(historical).max(absolute).multiply(d.rate());
    }

    private static Double amount(Map<String,Object> data, String key) {
        Object raw = data.get(key);
        if (raw==null || "".equals(raw)) return null;
        try {
            double value = Double.parseDouble(raw.toString());
            require(Double.isFinite(value) && value>=0);
            return value;
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    @PostMapping("/analysis")
    Report analyze(@RequestBody Audit audit) {
        require(audit.bills()!=null && audit.expected()!=null && audit.expected().size()<=120);
        var missing = new TreeSet<>(audit.expected());
        Set<Object> accounts = new HashSet<>();
        List<Finding> findings = new ArrayList<>();
        int count=0;
        double units=0, charges=0;
        boolean knownUnits=true, knownCharges=true;
        for (Bill bill : audit.bills()) {
            if (!bill.confirmed()) continue;
            var data = bill.data();
            require(data!=null);
            if (!(data.get("month") instanceof String month) || !audit.expected().contains(month)) continue;
            missing.remove(month);
            count++;
            Object account = data.get("account");
            if (account!=null && !"".equals(account)) accounts.add(account);
            Double kwh = amount(data,"kwh"), payable = amount(data,"payable");
            if (kwh==null) knownUnits=false; else units+=kwh;
            if (payable==null) knownCharges=false; else charges+=payable;
            Double contract=amount(data,"contract_demand"), recorded=amount(data,"recorded_demand");
            Double billed=amount(data,"billed_demand"), pf=amount(data,"pf"), wheeling=amount(data,"wheeling_kwh");
            boolean comparable = data.get("demand_unit")!=null && !"".equals(data.get("demand_unit"));
            require(!comparable || List.of("kW","kVA").contains(data.get("demand_unit")));
            require(pf==null || pf<=1);
            if (comparable && contract!=null && contract>0 && recorded!=null && recorded/contract<0.75)
                findings.add(new Finding(month,"Demand review","Recorded demand below 75% of comparable contract demand; investigate annual peak and tariff floor before reducing contract."));
            if (comparable && billed!=null && recorded!=null && billed>recorded)
                findings.add(new Finding(month,"Billing floor","Billed demand exceeds recorded demand; verify applicable minimum demand rule."));
            if (pf!=null && pf<0.9) findings.add(new Finding(month,"Power factor","Low PF screening flag; verify tariff and investigate electrical system."));
            if (wheeling!=null && wheeling>0) findings.add(new Finding(month,"Open access","Request supplier invoice and settlement statement before calculating total procurement savings."));
        }
        if (accounts.size()>1) findings.add(new Finding("Multiple","Account mismatch","More than one account in a single-connection audit. Separate and reconcile before aggregating."));
        boolean aggregate = accounts.size()<=1 && count>0;
        boolean complete = missing.isEmpty() && accounts.size()<=1;
        Double epi = complete && aggregate && knownUnits && audit.area()!=null && audit.area()>0
                && count==audit.expected().size() ? units/audit.area() : null;
        return new Report(count,missing,aggregate && knownUnits ? units : null,
                aggregate && knownCharges ? charges : null,complete,epi,findings);
    }
}
