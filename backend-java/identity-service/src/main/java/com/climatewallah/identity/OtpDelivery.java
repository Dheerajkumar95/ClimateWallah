package com.climatewallah.identity;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.mail.javamail.*;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

interface OtpDelivery {
    void send(String recipient,String code,String purpose);
}

@Component
final class SmtpOtpDelivery implements OtpDelivery {
    private final Environment env;

    SmtpOtpDelivery(Environment env) { this.env=env; }

    /** The setting names one address, or several separated by commas. Unset means that no code is sent. */
    static boolean allowed(String setting,String recipient) {
        return !recipient.isBlank() && Arrays.stream(setting.split(",")).map(String::strip).anyMatch(recipient::equalsIgnoreCase);
    }

    public void send(String recipient,String code,String purpose) {
        // Isolated identity rehearsals must never email arbitrary live recipients.
        if (!allowed(env.getProperty("CW_OTP_PREVIEW_RECIPIENT",""),recipient)) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        try {
            boolean ssl=env.getProperty("SMTP_USE_SSL",Boolean.class,false);
            boolean tls=env.getProperty("SMTP_USE_TLS",Boolean.class,true);
            if (ssl==tls) throw new IllegalStateException();
            var sender=new JavaMailSenderImpl();
            sender.setHost(env.getRequiredProperty("SMTP_HOST"));
            sender.setPort(env.getProperty("SMTP_PORT",Integer.class,ssl?465:587));
            sender.setUsername(env.getRequiredProperty("SMTP_USERNAME"));
            sender.setPassword(env.getRequiredProperty("SMTP_PASSWORD"));
            var props=sender.getJavaMailProperties();
            props.setProperty("mail.smtp.auth","true");
            props.setProperty("mail.smtp.ssl.enable",String.valueOf(ssl));
            props.setProperty("mail.smtp.ssl.checkserveridentity","true");
            props.setProperty("mail.smtp.starttls.enable",String.valueOf(tls));
            props.setProperty("mail.smtp.starttls.required",String.valueOf(tls));
            for (var key:List.of("connectiontimeout","timeout","writetimeout")) props.setProperty("mail.smtp."+key,"15000");
            var message=sender.createMimeMessage();
            var helper=new MimeMessageHelper(message,true,StandardCharsets.UTF_8.name());
            helper.setFrom(env.getProperty("SMTP_FROM_EMAIL",sender.getUsername()),env.getProperty("SMTP_FROM_NAME","ClimateWallah"));
            if (!env.getProperty("SMTP_REPLY_TO","").isBlank()) helper.setReplyTo(env.getProperty("SMTP_REPLY_TO"));
            helper.setTo(recipient);
            String title=purpose.equals("reset")?"Reset your password":"Verify your email";
            helper.setSubject("ClimateWallah | "+title);
            helper.setText(title+". Your code is "+code+". It expires in five minutes. Do not share this code.",
                    "<div style='font-family:Arial,sans-serif;background:#f4f7f5;padding:24px;color:#163b32'>"
                    +"<div style='background:white;max-width:480px;margin:auto;padding:32px;border-radius:18px'>"
                    +"<b>ClimateWallah</b><h2>"+title+"</h2><p>Enter this code in the window where you requested it.</p>"
                    +"<div style='background:#eaf5ef;text-align:center;font-size:30px;letter-spacing:6px;padding:18px'>"+code+"</div>"
                    +"<p>It expires in five minutes. Never share this code.</p><small>If you did not request this, ignore this email.</small></div></div>");
            sender.send(message);
        } catch (Exception unavailable) { throw new ResponseStatusException(SERVICE_UNAVAILABLE); }
    }
}
