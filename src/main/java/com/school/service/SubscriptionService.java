package com.school.service;

import com.school.model.Models.*;
import com.school.model.Repos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Suspends a school admin automatically when the paid subscription time is over (or no plan was ever set),
 * and lifts that suspension by itself once payment is recorded. A suspension made by hand is never touched.
 */
@Service
public class SubscriptionService {
    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);
    public static final String REASON = "SUBSCRIPTION";
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    /** paidUntil: first day not covered by payments (null = no plan or free plan). suspendsOn: paidUntil + grace. */
    public record Access(boolean expired, LocalDate paidUntil, LocalDate suspendsOn, String state) {}

    private final Repos.Schools schools;
    private final Repos.Users users;
    private final Repos.Payments payments;
    private final Repos.RefreshTokens tokens;
    private final Repos.Audits audits;
    private final MailService mail;
    @Value("${app.subscription-grace-days:3}") private int graceDays;
    @Value("${app.owner-email}") private String ownerEmail;

    public SubscriptionService(Repos.Schools schools, Repos.Users users, Repos.Payments payments,
                               Repos.RefreshTokens tokens, Repos.Audits audits, MailService mail) {
        this.schools = schools;
        this.users = users;
        this.payments = payments;
        this.tokens = tokens;
        this.audits = audits;
        this.mail = mail;
    }

    public int graceDays() { return graceDays; }

    /** This school's own grace days if the superadmin set them (0 = suspend immediately), else the default. */
    public int graceFor(School s) { return s.graceDays != null ? s.graceDays : graceDays; }

    public static LocalDate today() { return LocalDate.now(ZONE); }

    /** state: NO_PLAN, FREE, ACTIVE or EXPIRED. */
    public Access access(School s) {
        LocalDate today = today();
        if (s.cycleMonths == null) {
            // a new school gets the grace days to have its plan set
            LocalDate created = s.createdAt.atZone(ZONE).toLocalDate();
            LocalDate stop = created.plusDays(graceFor(s));
            return new Access(!today.isBefore(stop), null, stop, "NO_PLAN");
        }
        BigDecimal paid = payments.findBySchoolId(s.id).stream().map(p -> p.amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        LocalDate until = Calc.paidUntil(s.planStart, s.cycleMonths, s.cycleAmount, s.billedBefore, paid);
        if (until == null) return new Access(false, null, null, "FREE");
        LocalDate stop = until.plusDays(graceFor(s));
        boolean expired = !today.isBefore(stop);
        return new Access(expired, until, stop, expired ? "EXPIRED" : "ACTIVE");
    }

    /** Suspends or re-activates this school's admin to match its subscription. Safe to call any time. */
    public void enforce(School s) {
        User admin = users.findBySchoolId(s.id).orElse(null);
        if (admin == null || admin.role != Role.ADMIN) return;
        Access a = access(s);
        if (a.expired() && admin.status == Status.ACTIVE) {
            admin.status = Status.SUSPENDED;
            admin.suspendReason = REASON;
            admin.tokenVersion++;
            users.save(admin);
            tokens.deleteAll(tokens.findByUserId(admin.id));
            audit("AUTO_SUSPEND", s.name + ": " + ("NO_PLAN".equals(a.state()) ? "no subscription plan" : "subscription ended " + a.paidUntil()));
            notifySchool(s, "Your account has been suspended",
                    "<p>Dear " + MailService.esc(s.name) + ",</p><p>Your subscription period is over, so your school admin account has been "
                            + "suspended. Your data is safe. It will open again as soon as the payment is recorded.</p>");
        } else if (!a.expired() && admin.status == Status.SUSPENDED && REASON.equals(admin.suspendReason)) {
            admin.status = Status.ACTIVE;
            admin.suspendReason = null;
            users.save(admin);
            audit("AUTO_ACTIVATE", s.name + ": subscription is active again");
        }
    }

    public void enforceAll() {
        for (School s : schools.findByDeletedFalseOrderByNameAsc()) {
            try { enforce(s); } catch (RuntimeException e) { log.warn("Subscription check failed for school {}: {}", s.id, e.getMessage()); }
        }
    }

    /** Every minute, so a school whose time is over is blocked right after midnight even if nobody logs in. */
    @Scheduled(initialDelay = 30_000, fixedDelay = 60_000)
    public void scheduled() { enforceAll(); }

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() { enforceAll(); }

    /** Called once a day: emails the school 7, 3 and 1 day(s) before its admin account will be suspended. */
    public void warnSchools() {
        for (School s : schools.findByDeletedFalseOrderByNameAsc()) {
            Access a = access(s);
            if (a.suspendsOn() == null || a.expired()) continue;
            User admin = users.findBySchoolId(s.id).orElse(null);
            if (admin == null || admin.status != Status.ACTIVE) continue;
            long days = ChronoUnit.DAYS.between(today(), a.suspendsOn());
            if (days != 7 && days != 3 && days != 1) continue;
            notifySchool(s, "Subscription ends in " + days + " day(s)",
                    "<p>Dear " + MailService.esc(s.name) + ",</p><p>Your subscription is not paid beyond " + (a.paidUntil() == null ? "your trial" : a.paidUntil())
                            + ". Your admin account will be suspended on <b>" + a.suspendsOn() + "</b> unless the payment is made.</p>");
        }
    }

    private void notifySchool(School s, String title, String html) {
        if (s.email == null || s.email.isBlank()) return;
        try {
            mail.send(null, s.email, ownerEmail, title, title, html, null, null);
        } catch (ApiException e) {
            log.warn("Subscription mail to school {} not sent: {}", s.id, e.getMessage());
        }
    }

    private void audit(String action, String detail) {
        Audit a = new Audit();
        a.actor = "system";
        a.action = action;
        a.detail = detail;
        audits.save(a);
    }
}
