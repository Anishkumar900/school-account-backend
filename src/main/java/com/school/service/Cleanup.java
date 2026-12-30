package com.school.service;

import com.school.model.Repos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.time.Instant;

/**
 * Keeps the database small (Supabase free plans have a size limit).
 * Activity log: rows older than AUDIT_RETENTION_DAYS are deleted (0 = keep forever).
 * Also removes OTPs and refresh tokens that expired more than a day ago; they are useless.
 * Runs once at start and then every night (CLEANUP_CRON, India time).
 */
@Component
public class Cleanup {
    private static final Logger log = LoggerFactory.getLogger(Cleanup.class);
    private final Repos.Audits audits;
    private final Repos.Otps otps;
    private final Repos.RefreshTokens tokens;
    private final int auditDays;

    public Cleanup(Repos.Audits audits, Repos.Otps otps, Repos.RefreshTokens tokens,
                   @Value("${app.audit-retention-days:20}") int auditDays) {
        this.audits = audits;
        this.otps = otps;
        this.tokens = tokens;
        this.auditDays = auditDays;
    }

    @Scheduled(cron = "${app.cleanup-cron:0 30 2 * * *}", zone = "Asia/Kolkata")
    public void run() {
        Instant now = Instant.now();
        int logs = auditDays > 0 ? audits.deleteOlderThan(now.minus(Duration.ofDays(auditDays))) : 0;
        int codes = otps.deleteExpired(now.minus(Duration.ofDays(1)));
        int sessions = tokens.deleteExpired(now.minus(Duration.ofDays(1)));
        if (logs + codes + sessions > 0)
            log.info("Cleanup removed {} activity log rows, {} old OTPs, {} expired sessions", logs, codes, sessions);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        try { run(); } catch (RuntimeException e) { log.warn("Cleanup at start failed: {}", e.getMessage()); }
    }
}
