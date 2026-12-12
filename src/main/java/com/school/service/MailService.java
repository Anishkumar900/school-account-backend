package com.school.service;

import com.school.model.Models.School;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Sends all email through Brevo (https://www.brevo.com) transactional API. The old Gmail SMTP and Resend sending are gone. */
@Service
public class MailService {
    private static final Logger log = LoggerFactory.getLogger(MailService.class);
    private final BrevoClient brevo;
    private final String fromEmail;
    private final String fromName;
    private final MailJobs jobs;
    private final CryptoService crypto;
    private final String brevoUrl;
    /** Clients made from a school's own key (the key is the map key, it is never logged). */
    private final ConcurrentHashMap<String, BrevoClient> schoolClients = new ConcurrentHashMap<>();
    /** Small fixed pool with a waiting line: a slow mail service can never use up the web server's threads. */
    private final ThreadPoolExecutor pool;

    public MailService(MailJobs jobs, CryptoService crypto,
                       @Value("${app.mail.brevo-api-key:}") String apiKey,
                       @Value("${app.mail.brevo-url:https://api.brevo.com/v3}") String brevoUrl,
                       @Value("${app.mail.from-email:}") String fromEmail,
                       @Value("${app.mail.from-name:School Management}") String fromName,
                       @Value("${app.mail.threads:3}") int threads,
                       @Value("${app.mail.queue:200}") int queue) {
        this.jobs = jobs;
        this.crypto = crypto;
        this.brevoUrl = brevoUrl;
        this.brevo = new BrevoClient(apiKey, brevoUrl);
        this.fromEmail = fromEmail;
        this.fromName = fromName;
        if (!brevo.configured()) log.warn("BREVO_API_KEY is empty: no email (including the owner login OTP) can be sent");
        if (fromEmail == null || fromEmail.isBlank()) log.warn("MAIL_FROM_EMAIL is empty: set an address that is verified as a sender in Brevo");
        AtomicInteger n = new AtomicInteger();
        this.pool = new ThreadPoolExecutor(Math.max(1, threads), Math.max(1, threads), 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queue)), r -> {
                    Thread t = new Thread(r, "mail-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
    }

    @PreDestroy
    void stop() { pool.shutdown(); }

    public static String esc(String s) { return s == null ? "" : HtmlUtils.htmlEscape(s); }

    /** Branded HTML layout. "body" must already be safe HTML (use esc() on user values). */
    private String layout(School school, String title, String body) {
        String name = school == null ? "School Management" : school.name;
        String logo = school != null && school.logoUrl != null && school.logoUrl.startsWith("http")
                ? "<img src=\"" + esc(school.logoUrl) + "\" alt=\"logo\" height=\"56\" style=\"border-radius:8px\"><br>" : "";
        String foot = school == null ? "" : esc(school.address) + "<br>" + esc(school.phone) + " | " + esc(school.email);
        return "<div style=\"background:#f1f5f9;padding:24px;font-family:Arial,sans-serif\">"
             + "<div style=\"max-width:560px;margin:auto;background:#fff;border-radius:12px;overflow:hidden\">"
             + "<div style=\"background:#1e3a8a;color:#fff;padding:20px;text-align:center\">" + logo
             + "<b style=\"font-size:20px\">" + esc(name) + "</b></div>"
             + "<div style=\"padding:24px;color:#1f2937\"><h2 style=\"margin-top:0\">" + esc(title) + "</h2>" + body + "</div>"
             + "<div style=\"padding:14px;text-align:center;color:#6b7280;font-size:12px\">" + foot + "</div></div></div>";
    }

    /** Queues the OTP email and returns at once with a job id. onFail lets the caller allow a quick resend. */
    public String sendOtp(String to, String purposeText, String code, int validMinutes, Runnable onFail) {
        return sendAsync("OTP sent to " + to, null, onFail, null, to, null, "Your OTP: " + purposeText, purposeText,
                "<p>Use this code. It is valid for " + validMinutes + " minute" + (validMinutes == 1 ? "" : "s") + " and works once.</p>"
              + "<p style=\"font-size:32px;letter-spacing:8px;font-weight:bold\">" + code + "</p>"
              + "<p>If you did not ask for this, ignore this email and do not share the code.</p>", null, null);
    }

    /**
     * Sends in the background and returns a job id right away (the caller never waits for the mail service).
     * okMessage is shown when it was sent. onSuccess / onFail (optional) run on the background thread.
     */
    public String sendAsync(String okMessage, Runnable onSuccess, Runnable onFail, School school, String to, String cc,
                            String subject, String title, String body, String fileName, byte[] file) {
        String id = jobs.create("Sending email to " + to + "...");
        try {
            pool.execute(() -> {
                jobs.update(id, MailJobs.State.SENDING, "Sending email to " + to + "...");
                try {
                    send(school, to, cc, subject, title, body, fileName, file);
                    if (onSuccess != null) onSuccess.run();
                    jobs.update(id, MailJobs.State.SENT, okMessage);
                } catch (ApiException e) {
                    if (onFail != null) onFail.run();
                    jobs.update(id, MailJobs.State.FAILED, e.getMessage());
                } catch (Exception e) {
                    log.error("Background email to {} failed", to, e);
                    if (onFail != null) onFail.run();
                    jobs.update(id, MailJobs.State.FAILED, "Email could not be sent. Please try again");
                }
            });
        } catch (RejectedExecutionException e) {
            jobs.update(id, MailJobs.State.FAILED, "Too many emails are waiting. Please try again in a minute");
            if (onFail != null) onFail.run();
        }
        return id;
    }

    /**
     * Sends through Brevo. The sender address is always MAIL_FROM_EMAIL (verified in Brevo); for a school the display
     * name is the school name and replies go to the school's own email. cc = the admin, so the school gets a copy.
     */
    public void send(School school, String to, String cc, String subject, String title, String body,
                     String fileName, byte[] file) {
        try {
            String name = school == null || school.name == null ? fromName : school.name;
            String replyTo = school != null && school.email != null && school.email.contains("@") ? school.email.trim() : null;
            String copy = cc != null && !cc.equalsIgnoreCase(to) ? cc : null;
            BrevoClient client = brevo;
            String from = fromEmail;
            if (hasOwnKey(school)) {            // the school saved its own Brevo key and sender: use them
                client = schoolClients.computeIfAbsent(crypto.decrypt(school.mailKeyEnc), k -> new BrevoClient(k, brevoUrl));
                from = school.mailFromEmail.trim();
                if (school.mailFromName != null && !school.mailFromName.isBlank()) name = school.mailFromName;
            }
            client.send(name, from, to, copy, replyTo, subject,
                    layout(school, title, body), fileName, file);
        } catch (BrevoClient.SendException e) {
            log.error("Email to {} failed (status {}): {}", to, e.status, e.getMessage());
            throw new ApiException(HttpStatus.BAD_GATEWAY, e.getMessage());
        } catch (Exception e) {
            log.error("Email to {} failed", to, e);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Email could not be sent. Please try again");
        }
    }

    public static boolean hasOwnKey(School s) {
        return s != null && s.mailKeyEnc != null && !s.mailKeyEnc.isBlank() && s.mailFromEmail != null && !s.mailFromEmail.isBlank();
    }

    public record Recipient(String email, String name) {}

    /**
     * One background job that mails the same message to many people, each with their own name in place of {name}.
     * Progress shows as "Sending 3 of 20", the end as "Sent 19, failed 1".
     */
    public String sendBulk(School school, List<Recipient> to, String subject, String message, String cc) {
        String id = jobs.create("Sending " + to.size() + " email(s)...");
        try {
            pool.execute(() -> {
                int ok = 0, bad = 0, n = 0;
                String firstError = null;
                for (Recipient r : to) {
                    jobs.update(id, MailJobs.State.SENDING, "Sending " + (++n) + " of " + to.size() + "...");
                    try {
                        String text = esc(message).replace("{name}", esc(r.name())).replace("\r\n", "\n").replace("\n", "<br>");
                        send(school, r.email(), cc, subject, subject, "<p>" + text + "</p>", null, null);
                        ok++;
                    } catch (RuntimeException e) {
                        bad++;
                        if (firstError == null) firstError = e.getMessage();
                    }
                }
                String done = "Sent " + ok + (ok == 1 ? " email" : " emails") + (bad > 0 ? ", " + bad + " failed (" + firstError + ")" : "");
                jobs.update(id, ok == 0 ? MailJobs.State.FAILED : MailJobs.State.SENT, done);
            });
        } catch (RejectedExecutionException e) {
            jobs.update(id, MailJobs.State.FAILED, "Too many emails are waiting. Please try again in a minute");
        }
        return id;
    }
}
