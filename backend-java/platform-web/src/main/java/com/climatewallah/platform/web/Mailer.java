package com.climatewallah.platform.web;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.*;

/** Sends one message over SMTP. The settings have the same names as in the existing application. */
public class Mailer {
    public record Attachment(String name,String type,byte[] content) {}
    /** A stable id lets a mailbox recognize a message that was sent again after an interrupted attempt. */
    public record Letter(String id,String to,String subject,String text,String html,List<Attachment> files) {}

    private final Environment env;

    public Mailer(Environment env) { this.env=env; }

    /** The setting names one address, or several separated by commas. Unset means that nobody is listed. */
    public static boolean listed(String setting,String recipient) {
        return !recipient.isBlank() && Arrays.stream(setting.split(",")).map(String::strip).anyMatch(recipient::equalsIgnoreCase);
    }

    /** The list named by the setting, or everyone in a release that is open to the public. */
    public static boolean audience(Environment env,String setting,String recipient) {
        return Databases.everyone(env) ? !recipient.isBlank() : listed(env.getProperty(setting,""),recipient);
    }

    /** Notices are sent only when mail is switched on and complete. Codes have their own rule in the identity service. */
    public boolean enabled() {
        return env.getProperty("EMAIL_ENABLED",Boolean.class,false)
                && java.util.stream.Stream.of("SMTP_HOST","SMTP_USERNAME","SMTP_PASSWORD").noneMatch(k -> env.getProperty(k,"").isBlank());
    }

    /** Without an open audience the services never write to a person who is not on the list. */
    public boolean permitted(String recipient) {
        return audience(env,"CW_MAIL_PREVIEW_RECIPIENT",recipient);
    }

    /** The desk that receives enquiries of visitors. */
    public String desk() {
        for (String key:List.of("ENQUIRY_NOTIFY_EMAIL","SMTP_REPLY_TO","SMTP_FROM_EMAIL","SMTP_USERNAME"))
            if (!env.getProperty(key,"").isBlank()) return env.getProperty(key).strip();
        return "";
    }

    /** The address of the application for links, or an empty text when it is unset or not safe to send. */
    public String site() {
        String url=env.getProperty("FRONTEND_URL","").strip().replaceFirst("/+$","");
        return url.matches("https://[A-Za-z0-9.-]+(:[0-9]+)?|http://localhost(:[0-9]+)?") ? url : "";
    }

    public boolean setting(String key,boolean fallback) { return env.getProperty(key,Boolean.class,fallback); }

    public void send(Letter letter) throws Exception {
        boolean ssl=env.getProperty("SMTP_USE_SSL",Boolean.class,false);
        boolean tls=env.getProperty("SMTP_USE_TLS",Boolean.class,true);
        if (ssl==tls) throw new IllegalStateException("Choose either SMTP_USE_SSL or SMTP_USE_TLS");
        var sender=new JavaMailSenderImpl();
        sender.setHost(env.getRequiredProperty("SMTP_HOST"));
        sender.setPort(env.getProperty("SMTP_PORT",Integer.class,ssl?465:587));
        sender.setUsername(env.getRequiredProperty("SMTP_USERNAME"));
        // Application passwords are often copied with the spaces that the provider shows.
        sender.setPassword(env.getRequiredProperty("SMTP_PASSWORD").replace(" ",""));
        var props=sender.getJavaMailProperties();
        props.setProperty("mail.smtp.auth","true");
        props.setProperty("mail.smtp.ssl.enable",String.valueOf(ssl));
        props.setProperty("mail.smtp.ssl.checkserveridentity","true");
        props.setProperty("mail.smtp.starttls.enable",String.valueOf(tls));
        props.setProperty("mail.smtp.starttls.required",String.valueOf(tls));
        for (var key:List.of("connectiontimeout","timeout","writetimeout")) props.setProperty("mail.smtp."+key,"15000");
        var message=letter.id()==null ? sender.createMimeMessage() : new Identified(sender.getSession(),letter.id());
        var helper=new MimeMessageHelper(message,true,StandardCharsets.UTF_8.name());
        helper.setFrom(env.getProperty("SMTP_FROM_EMAIL",sender.getUsername()),env.getProperty("SMTP_FROM_NAME","ClimateWallah"));
        if (!env.getProperty("SMTP_REPLY_TO","").isBlank()) helper.setReplyTo(env.getProperty("SMTP_REPLY_TO"));
        helper.setTo(letter.to());
        helper.setSubject(letter.subject());
        helper.setText(letter.text(),letter.html());
        for (var file:letter.files()) helper.addAttachment(file.name(),new ByteArrayResource(file.content()),file.type());
        sender.send(message);
    }

    private static final class Identified extends jakarta.mail.internet.MimeMessage {
        private final String id;
        Identified(jakarta.mail.Session session,String id) {
            super(session);
            this.id=UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)).toString();
        }
        @Override protected void updateMessageID() throws jakarta.mail.MessagingException {
            setHeader("Message-ID","<"+id+"@climatewallah>");
        }
    }
}
