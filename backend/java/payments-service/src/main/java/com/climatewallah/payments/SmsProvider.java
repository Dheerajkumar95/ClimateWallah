package com.climatewallah.payments;

import java.util.List;
import org.bson.Document;

/**
 * An SMS company that makes and checks the codes. Another company needs one more component with this interface:
 * the settings page, the verification form and the limits stay as they are.
 */
interface SmsProvider {
    /** One value that the Super Admin types. A secret value is stored encrypted and never shown again. */
    record Setting(String key,String label,String pattern,boolean secret) {}

    String id();
    String label();
    List<Setting> settings();
    /** Both calls answer false when the company refuses the number or the code. The number has the form +919876543210. */
    boolean send(Document settings,String phone);
    boolean matches(Document settings,String phone,String code);
}
