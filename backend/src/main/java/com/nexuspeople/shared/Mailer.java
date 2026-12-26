package com.nexuspeople.shared;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Date;
import java.util.Properties;

/**
 * Envio de e-mail pelo servidor definido na instalação. Sem ele, a plataforma funciona igual e nada é enviado.
 * Chamar fora de transação: o servidor pode demorar. Endereços e conteúdo não vão para o log.
 */
@Component
public class Mailer {
    private static final Logger log = LoggerFactory.getLogger(Mailer.class);
    private static final String TIMEOUT = "10000";

    /** Servidor fora do ar ou recusando tudo: vale tentar de novo mais tarde. */
    public static class Unavailable extends Exception {
        Unavailable(Throwable cause) { super(cause); }
    }

    private final NexusProperties.Mail config;
    private final String publicUrl;
    private final boolean enabled;

    Mailer(NexusProperties properties) {
        this.config = properties.mail();
        this.publicUrl = properties.publicUrl() == null ? "" : properties.publicUrl().strip().replaceAll("/+$", "");
        this.enabled = config != null && filled(config.host());
        if (!enabled) return;
        if (!filled(config.from())) throw new IllegalStateException("Para enviar e-mails, preencha NEXUS_SMTP_FROM.");
        var url = URI.create(publicUrl);
        if (url.getHost() == null || !"https".equals(url.getScheme()) && !("http".equals(url.getScheme()) && url.getHost().equals("localhost")))
            throw new IllegalStateException("Para enviar e-mails, preencha NEXUS_PUBLIC_URL com o endereço da plataforma, começando por https://.");
        if (config.security() == NexusProperties.Mail.Security.NONE) log.warn("E-mail sem criptografia (NEXUS_SMTP_SECURITY=none): use só com um servidor da própria rede.");
    }

    public boolean enabled() { return enabled; }

    /** @param path endereço dentro da plataforma, começando por / */
    public String link(String path) { return publicUrl + path; }

    /** @return falso quando o servidor recusou este destinatário; insistir não adianta */
    public boolean send(String to, String subject, String body) throws Unavailable { return send(to, subject, body, null); }

    /** @param replyTo para onde vai a resposta de quem recebe; nulo quando ninguém a lê */
    public boolean send(String to, String subject, String body, String replyTo) throws Unavailable {
        var p = new Properties();
        p.put("mail.smtp.host", config.host());
        p.put("mail.smtp.port", String.valueOf(config.port()));
        p.put("mail.smtp.connectiontimeout", TIMEOUT);
        p.put("mail.smtp.timeout", TIMEOUT);
        p.put("mail.smtp.writetimeout", TIMEOUT);
        p.put("mail.smtp.ssl.checkserveridentity", "true");
        p.put("mail.smtp.ssl.enable", String.valueOf(config.security() == NexusProperties.Mail.Security.SSL));
        p.put("mail.smtp.starttls.enable", String.valueOf(config.security() == NexusProperties.Mail.Security.STARTTLS));
        p.put("mail.smtp.starttls.required", String.valueOf(config.security() == NexusProperties.Mail.Security.STARTTLS));
        p.put("mail.smtp.auth", String.valueOf(filled(config.user())));
        var message = new MimeMessage(Session.getInstance(p));
        try {
            message.setFrom(new InternetAddress(config.from(), true));
            message.setRecipient(Message.RecipientType.TO, new InternetAddress(to, true));
            if (replyTo != null) message.setReplyTo(new InternetAddress[]{new InternetAddress(replyTo, true)});
            message.setSubject(subject.replaceAll("\\p{Cntrl}+", " "), "UTF-8");
            message.setText(body, "UTF-8");
            message.setHeader("Auto-Submitted", "auto-generated");
            message.setSentDate(new Date());
        } catch (MessagingException e) {
            return false;
        }
        try {
            if (filled(config.user())) Transport.send(message, config.user(), config.password()); else Transport.send(message);
            return true;
        } catch (SendFailedException e) {
            return false;
        } catch (MessagingException e) {
            throw new Unavailable(e);
        }
    }

    private static boolean filled(String text) { return text != null && !text.isBlank(); }
}
