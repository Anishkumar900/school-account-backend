package com.school.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Progress of emails that are sent in the background (OTP codes, documents, reminders).
 * The API answers at once with a job id; the browser asks /api/jobs/{id} until the state is SENT or FAILED.
 * Kept in memory only and forgotten after 30 minutes. The text never contains private data.
 */
@Service
public class MailJobs {
    public enum State { QUEUED, SENDING, SENT, FAILED }

    public record Job(String id, State state, String message, Instant at) {
        public boolean done() { return state == State.SENT || state == State.FAILED; }
    }

    private static final int MAX_JOBS = 5000;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    public String create(String message) {
        if (jobs.size() > MAX_JOBS) purge();
        String id = UUID.randomUUID().toString();
        jobs.put(id, new Job(id, State.QUEUED, message, Instant.now()));
        return id;
    }

    /** A job that is already finished. Used so "unknown account" answers look exactly like real ones. */
    public String finished(String message) {
        String id = create(message);
        update(id, State.SENT, message);
        return id;
    }

    public void update(String id, State state, String message) {
        jobs.computeIfPresent(id, (k, old) -> new Job(k, state, message, Instant.now()));
    }

    public Optional<Job> get(String id) { return Optional.ofNullable(jobs.get(id)); }

    @Scheduled(fixedDelay = 600_000, initialDelay = 600_000)
    public void purge() {
        Instant limit = Instant.now().minusSeconds(30 * 60L);
        jobs.values().removeIf(j -> j.at().isBefore(limit));
    }
}
