package com.climatewallah.migration;

import java.util.Map;
import java.util.TreeMap;

final class Ownership {
    static final Map<String, String> OWNERS = owners();

    private static Map<String, String> owners() {
        var map = new TreeMap<String, String>();
        add(map, "identity", "admins auth_sessions counters login_attempts pending_password_resets "
                + "pending_registrations pending_reviewer_registrations profile_avatars reviewer_applications "
                + "reviewer_documents reviewer_welcome_attachments team_events");
        add(map, "public", "about assessment_questions assessment_results blog_posts bookings certification_results "
                + "certification_rules documents enquiries events ghg_calculations homepage industries leads legal_pages "
                + "media methodology_steps partners projects resources seo_settings services website_settings");
        add(map, "cert", "certification_checklists certification_projects certification_types review_assignments");
        add(map, "energy", "energy_actions energy_ai_reports energy_assets energy_auditor_applications energy_audits "
                + "energy_bills energy_buildings energy_credentials energy_documents energy_events energy_requests "
                + "energy_reviews energy_scenarios energy_signup_limits energy_tariffs energy_visits");
        add(map, "docs", "uploads_fs.files uploads_fs.chunks energy_files.files energy_files.chunks");
        add(map, "pay", "marketplace_settings payment_orders plan_usage");
        add(map, "earn", "payouts reviewer_earnings");
        add(map, "room", "room_messages energy_messages");
        add(map, "views", "notifications audit_logs");
        add(map, "ai", "energy_ai_settings");
        return Map.copyOf(map);
    }

    private static void add(Map<String, String> map, String owner, String names) {
        for (String name : names.split(" ")) {
            if (map.put(name, "cw_" + owner) != null) throw new IllegalStateException(name);
        }
    }

    static String destination(String name, String run) {
        if (!OWNERS.containsKey(name) || !run.matches("[a-z][a-z0-9_]{0,23}")) {
            throw new IllegalArgumentException("Unknown collection or invalid run name");
        }
        return OWNERS.get(name) + "_stage_" + run;
    }
}
