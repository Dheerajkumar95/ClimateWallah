package com.climatewallah.certification;

import java.util.*;
import java.time.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("rehearsal")
@RequestMapping("/internal/assessment")
final class AssessmentRules {
    record Criterion(String id, String code, boolean mandatory, double max_points) {}
    record Category(String id, double max_points, List<Criterion> criteria) {}
    record Band(double min, double max, String band) {}
    record Template(Boolean under_configuration, double total_max, List<Category> categories, List<Band> thresholds) {
        /** Reads a stored template. Lists do this for every project, so there is no detour over JSON. */
        static Template of(org.bson.Document stored) {
            return new Template(stored.get("under_configuration") instanceof Boolean pending ? pending : null, number(stored.get("total_max")),
                    rows(stored, "categories", category -> new Category(category.getString("id"), number(category.get("max_points")),
                            rows(category, "criteria", row -> new Criterion(row.getString("id"), Objects.toString(row.get("code"), null),
                                    Boolean.TRUE.equals(row.get("mandatory")), number(row.get("max_points")))))),
                    rows(stored, "thresholds", band -> new Band(number(band.get("min")), number(band.get("max")), band.getString("band"))));
        }
        private static <T> List<T> rows(org.bson.Document from, String key, java.util.function.Function<org.bson.Document,T> read) {
            var rows = from.getList(key, org.bson.Document.class);
            return rows == null ? null : rows.stream().map(read).toList();
        }
    }
    record Request(Template template, Map<String,Map<String,Object>> responses, String points_key,
                   Map<String,Map<String,Object>> decisions) {}
    record Score(boolean under_configuration, double claimed_total, double total_max, String band,
                 Map<String,Double> categories, Boolean mandatory_ok) {}

    private static double number(Object value) {
        if (value == null) return 0;
        try {
            double n = Double.parseDouble(value.toString());
            return Double.isFinite(n) ? n : 0;
        } catch (NumberFormatException ignored) { return 0; }
    }

    private static double rounded(double n) {
        return new java.math.BigDecimal(n).setScale(1, java.math.RoundingMode.HALF_EVEN).doubleValue();
    }

    @PostMapping("/score")
    Score score(@RequestBody Request input) {
        return calculate(input);
    }

    static Score calculate(Request input) {
        Template template = input.template();
        if (template == null || Boolean.TRUE.equals(template.under_configuration()) || template.categories() == null)
            return new Score(true,0,0,"Pending",Map.of(),null);
        var scores = new LinkedHashMap<String,Double>();
        boolean met = true;
        double total = 0;
        for (var category : template.categories()) {
            double subtotal = 0;
            for (var row : category.criteria()) {
                var answer = input.responses() == null ? null : input.responses().get(row.id());
                if (row.mandatory()) {
                    met &= answer != null && Boolean.TRUE.equals(answer.get("met"));
                } else if (answer != null) {
                    subtotal += Math.max(0, Math.min(row.max_points(), number(answer.get(input.points_key()))));
                }
            }
            subtotal = Math.min(subtotal,category.max_points());
            scores.put(category.id(), rounded(subtotal));
            total += subtotal;
        }
        total = rounded(Math.min(total, template.total_max()));
        String band = "Uncertified";
        if (template.thresholds()!=null) for (var threshold : template.thresholds()) {
            if (threshold.min() <= total && total <= threshold.max()) {
                if (threshold.band()!=null && !threshold.band().isEmpty()) band = threshold.band();
                break;
            }
        }
        return new Score(false,total,template.total_max(),band,scores,met);
    }

    @PostMapping("/unresolved")
    List<String> unresolved(@RequestBody Request input) {
        List<String> codes = new ArrayList<>();
        for (var category : input.template().categories()) for (var row : category.criteria()) {
            var answer = input.responses().getOrDefault(row.id(),Map.of());
            Object status = input.decisions().getOrDefault(row.id(),Map.of()).getOrDefault("status","");
            if (List.of("Changes requested","Resubmitted").contains(status)
                    || ((row.mandatory() || number(answer.get("claimed_points")) != 0)
                    && !List.of("Approved","Partial approval","Rejected").contains(status))) codes.add(row.code());
        }
        return codes;
    }

    record Decision(Boolean mandatory, Integer claimed_points, String action, String feedback, Integer points) {
        Decision {
            mandatory = Boolean.TRUE.equals(mandatory);
            claimed_points = Objects.requireNonNullElse(claimed_points,0);
            points = Objects.requireNonNullElse(points,0);
        }
    }

    @PostMapping("/decision")
    Map<String,Object> decision(@RequestBody Decision d) {
        var outcomes = Map.of("approve","Approved","reject","Rejected","partial","Partial approval","request","Changes requested");
        String feedback = Objects.toString(d.feedback(),"").strip();
        String error = d.action()==null || !outcomes.containsKey(d.action()) || feedback.length()>2000 ? ""
                : !d.mandatory() && d.claimed_points()<=0 ? "Add the authorised claim before reviewing it."
                : !"approve".equals(d.action()) && feedback.isEmpty() ? "Please explain the decision."
                : "partial".equals(d.action()) && (d.mandatory() || d.points()<1 || d.points()>=d.claimed_points())
                        ? "Select fewer points than claimed and at least one." : null;
        if (error != null) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,error.isEmpty()?null:error);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("status",outcomes.get(d.action()));
        result.put("feedback",feedback);
        result.put("at",Instant.now().toString());
        if (!"request".equals(d.action())) {
            if (d.mandatory()) result.put("met","approve".equals(d.action()));
            else result.put("recommended_points",switch(d.action()) {
                case "approve" -> d.claimed_points();
                case "partial" -> d.points();
                default -> 0;
            });
        }
        return result;
    }
}
