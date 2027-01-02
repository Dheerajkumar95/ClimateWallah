package com.climatewallah.energy;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Component
@Profile("energy-preview")
final class BillData {
    private static final String[] TEXT=("provider tariff account meter month demand_unit bill_number bill_date due_date "
            +"period_start period_end customer_name issuer supply_voltage supply_type").split(" ");
    private static final String[] NUMBERS=("contract_demand recorded_demand billed_demand kwh kvah wheeling_kwh pf energy_charge "
            +"demand_charge css payable sanctioned_kw contract_kva net_grid_kwh electricity_duty fuel_adjustment wheeling_charge "
            +"excess_demand_penalty low_pf_surcharge late_fee rebate arrears load_factor meter_multiplier").split(" ");
    private final String token;
    private final URI endpoint;
    // The Python worker accepts HTTP/1.1. An upgrade offer makes production uvicorn drop the request body.
    private final HttpClient client=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    BillData(@Value("${CW_AI_BRIDGE_TOKEN:}") String token,@Value("${CW_AI_BRIDGE_PORT:18912}") int port) {
        if (port<1 || port>65535) throw new IllegalArgumentException("Invalid AI bridge port");
        this.token=token;
        endpoint=URI.create("http://127.0.0.1:"+port+"/internal/v1/bill");
    }

    private static Double amount(Object raw,boolean signed) {
        if (raw==null || "".equals(raw)) return null;
        if (raw instanceof Number || raw instanceof String) {
            try {
                double n=Double.parseDouble(raw.toString());
                if (Double.isFinite(n) && (n>=0 || signed)) return n;
            } catch (NumberFormatException bad) { throw new ResponseStatusException(BAD_REQUEST); }
        }
        throw new ResponseStatusException(BAD_REQUEST);
    }

    static Document normalize(Map<?,?> input) {
        var data=new Document();
        for (String key : TEXT) {
            Object raw=input.get(key);
            if (raw!=null && (!(raw instanceof String text) || text.length()>250)) throw new ResponseStatusException(BAD_REQUEST);
            data.put(key,raw);
        }
        String unit=data.getString("demand_unit");
        if (unit!=null && !Set.of("","kW","kVA").contains(unit)) throw new ResponseStatusException(BAD_REQUEST);
        if ("".equals(unit)) data.put("demand_unit",null);
        String month=data.getString("month");
        if (month!=null && !month.isEmpty()) EnergyInput.months(month);
        for (String key : NUMBERS) {
            var n=amount(input.get(key),false);
            if (n!=null && n>1 && (key.equals("pf") || key.equals("load_factor"))) throw new ResponseStatusException(BAD_REQUEST);
            data.put(key,n);
        }
        data.put("tod",null);
        if (input.get("tod")!=null) {
            if (!(input.get("tod") instanceof List<?> slots) || slots.size()>24) throw new ResponseStatusException(BAD_REQUEST);
            var values=new ArrayList<Document>();
            for (Object item : slots) {
                if (!(item instanceof Map<?,?> slot) || !Set.of("label","units","adjustment","start","end","unit").containsAll(slot.keySet()))
                    throw new ResponseStatusException(BAD_REQUEST);
                var row=new Document();
                for (String key : List.of("label","start","end","unit")) if (slot.containsKey(key)) {
                    Object v=slot.get(key);
                    if (v!=null && (!(v instanceof String s) || s.length()>80)) throw new ResponseStatusException(BAD_REQUEST);
                    row.put(key,v);
                }
                values.add(row.append("units",amount(slot.get("units"),false)).append("adjustment",amount(slot.get("adjustment"),true)));
            }
            data.put("tod",values);
        }
        return data;
    }

    Document extract(byte[] pdf,String month,boolean consent) {
        if (token.length()>=32) {
            var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(30))
                    .header("Content-Type","application/pdf").header("Authorization","Bearer "+token)
                    .header("X-Owner-Consent",Boolean.toString(consent)).POST(HttpRequest.BodyPublishers.ofByteArray(pdf)).build();
            try {
                var result=client.send(request,HttpResponse.BodyHandlers.ofString());
                if (result.statusCode()==200 && result.body().length()<=100000) {
                    var response=Document.parse(result.body());
                    var data=normalize(response.get("data",Document.class));
                    String status=response.getString("status");
                    if (data.get("month")!=null && !month.equals(data.get("month"))) status="Billing month mismatch; verify before confirming";
                    return new Document("data",data).append("extraction_status",status);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            } catch (java.io.IOException | RuntimeException unavailable) {
                // The document remains unconfirmed and can be entered by hand.
            }
        }
        return new Document("data",normalize(Map.of())).append("extraction_status","manual entry required");
    }
}
