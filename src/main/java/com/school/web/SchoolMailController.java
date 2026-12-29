package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.ApiException;
import com.school.service.CryptoService;
import com.school.service.MailService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/**
 * Email form of the school admin: write one message, choose a student, a staff member, a class or everyone, and send.
 * Also the school's own email key (Brevo): when saved, every email of this school is sent with it.
 */
@RestController
@RequestMapping("/api/school/email")
public class SchoolMailController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    /** One send never goes to more than this many people (Brevo free plan: 300 emails a day for the whole account). */
    static final int MAX_RECIPIENTS = 200;
    private final Tenant tenant;
    private final Repos.Schools schools;
    private final Repos.Students students;
    private final Repos.StaffRepo staff;
    private final MailService mail;
    private final CryptoService crypto;

    public SchoolMailController(Tenant tenant, Repos.Schools schools, Repos.Students students, Repos.StaffRepo staff,
                                MailService mail, CryptoService crypto) {
        this.tenant = tenant;
        this.schools = schools;
        this.students = students;
        this.staff = staff;
        this.mail = mail;
        this.crypto = crypto;
    }

    private static boolean ok(String e) { return e != null && e.contains("@") && !e.isBlank(); }

    @PostMapping("/send")
    public Map<String, Object> send(@Valid @RequestBody Dto.MailIn in) {
        Long sid = tenant.id();
        School school = tenant.school();
        Map<String, MailService.Recipient> to = new LinkedHashMap<>();
        int noEmail = 0;
        List<Long> ids = in.ids() == null ? List.of() : in.ids();
        switch (in.type()) {
            case "STUDENTS", "CLASS", "ALL_STUDENTS" -> {
                for (Student s : years.list(students.findBySchoolIdAndActiveTrue(sid), null, true)) {
                    boolean pick = switch (in.type()) {
                        case "STUDENTS" -> ids.contains(s.id);
                        case "CLASS" -> s.classId != null && s.classId.equals(in.classId());
                        default -> true;
                    };
                    if (!pick) continue;
                    if (ok(s.email)) to.putIfAbsent(s.email.toLowerCase(), new MailService.Recipient(s.email.trim(), s.name)); else noEmail++;
                }
            }
            case "STAFF", "ALL_STAFF" -> {
                for (Staff s : staff.findBySchoolId(sid)) {
                    if (!s.active || ("STAFF".equals(in.type()) && !ids.contains(s.id))) continue;
                    if (ok(s.email)) to.putIfAbsent(s.email.toLowerCase(), new MailService.Recipient(s.email.trim(), s.name)); else noEmail++;
                }
            }
            case "CUSTOM" -> {
                for (String e : in.emails() == null ? List.<String>of() : in.emails())
                    if (ok(e)) to.putIfAbsent(e.toLowerCase(), new MailService.Recipient(e.trim(), "Sir / Madam"));
            }
            default -> throw ApiException.bad("Choose who should get the email");
        }
        if (to.isEmpty()) throw ApiException.bad(noEmail > 0
                ? "None of the chosen people has an email address saved. Add it in their details first"
                : "Choose at least one person");
        if (to.size() > MAX_RECIPIENTS) throw ApiException.bad("At most " + MAX_RECIPIENTS + " emails in one send. Choose a class or fewer people");
        String cc = in.copyMe() && ok(school.email) ? school.email : null;
        String job = mail.sendBulk(school, new ArrayList<>(to.values()), in.subject().trim(), in.message().trim(), cc);
        return Map.of("message", "Sending " + to.size() + " email(s)..." + (noEmail > 0 ? " " + noEmail + " skipped (no email address)" : ""),
                "jobId", job, "count", to.size(), "skipped", noEmail);
    }

    // ---- the school's own email key ----

    private Map<String, Object> settings(School s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("senderEmail", s.mailFromEmail);
        m.put("senderName", s.mailFromName);
        m.put("ownKey", MailService.hasOwnKey(s));
        String key = MailService.hasOwnKey(s) ? crypto.decrypt(s.mailKeyEnc) : "";
        m.put("keyHint", key.length() > 8 ? key.substring(0, 4) + "••••" + key.substring(key.length() - 4) : (key.isEmpty() ? "" : "••••"));
        return m;
    }

    @GetMapping("/settings")
    public Map<String, Object> getSettings() { return settings(tenant.school()); }

    /** Leave the key empty to keep the saved key and only change the sender. */
    @PutMapping("/settings")
    public Map<String, Object> saveSettings(@Valid @RequestBody Dto.MailKeyIn in) {
        School s = tenant.school();
        boolean hasKey = in.apiKey() != null && !in.apiKey().isBlank();
        if (!hasKey && (s.mailKeyEnc == null || s.mailKeyEnc.isBlank()))
            throw ApiException.bad("Enter the Brevo API key (it starts with xkeysib-)");
        s.mailFromEmail = in.senderEmail().trim();
        s.mailFromName = in.senderName() == null || in.senderName().isBlank() ? null : in.senderName().trim();
        if (hasKey) s.mailKeyEnc = crypto.encrypt(in.apiKey().trim());
        schools.save(s);
        return settings(s);
    }

    /** Back to the system email key. */
    @DeleteMapping("/settings")
    public Map<String, Object> clearSettings() {
        School s = tenant.school();
        s.mailKeyEnc = null;
        s.mailFromEmail = null;
        s.mailFromName = null;
        schools.save(s);
        return settings(s);
    }

    @PostMapping("/settings/test")
    public Map<String, Object> test() {
        School s = tenant.school();
        String to = MailService.hasOwnKey(s) ? s.mailFromEmail : s.email;
        if (!ok(to)) throw ApiException.bad("Save a sender email first");
        String job = mail.sendAsync("Test email sent to " + to, null, null, s, to, null, "Test email from " + s.name, "Test email",
                "<p>This is a test. Your school email settings work.</p>", null, null);
        return Map.of("message", "Sending a test email to " + to + "...", "jobId", job);
    }
}
