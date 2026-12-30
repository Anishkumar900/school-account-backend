package com.school.service;

import com.school.web.SuperController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.stream.Collectors;

/** Every day at 9 AM (server time) emails the owner a summary of subscription alerts. */
@Component
public class Reminders {
    private static final Logger log = LoggerFactory.getLogger(Reminders.class);
    private final SuperController superController;
    private final MailService mail;
    private final SubscriptionService subscription;
    @Value("${app.owner-email}") private String ownerEmail;

    public Reminders(SuperController superController, MailService mail, SubscriptionService subscription) {
        this.superController = superController;
        this.subscription = subscription;
        this.mail = mail;
    }

    @Scheduled(cron = "0 0 9 * * *")
    public void daily() {
        subscription.enforceAll();
        subscription.warnSchools();
        String items = superController.notifications().stream()
                .filter(n -> !"info".equals(n.get("level")))
                .map(n -> "<li><b>" + MailService.esc((String) n.get("school")) + "</b>: "
                        + MailService.esc((String) n.get("message")) + "</li>")
                .collect(Collectors.joining());
        if (items.isEmpty()) return;
        try {
            mail.send(null, ownerEmail, null, "Subscription alerts", "Today's alerts", "<ul>" + items + "</ul>", null, null);
        } catch (ApiException e) {
            log.warn("Daily reminder not sent: {}", e.getMessage());
        }
    }
}
