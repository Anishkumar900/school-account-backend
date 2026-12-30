package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.*;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

@RestController
@RequestMapping("/api/super")
public class SuperController {
    private final Repos.Users users;
    private final Repos.Schools schools;
    private final Repos.Payments payments;
    private final Repos.Audits audits;
    private final Repos.Students students;
    private final Repos.StaffRepo staff;
    private final Repos.RefreshTokens tokens;
    private final PasswordEncoder encoder;
    private final OtpService otp;
    private final ImageService images;
    private final MailService mail;
    private final SubscriptionService subscription;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Value("${app.owner-email}") private String ownerEmail;
    @Value("${app.max-superadmins}") private int maxSuperadmins;

    public SuperController(Repos.Users users, Repos.Schools schools, Repos.Payments payments, Repos.Audits audits,
                           Repos.Students students, Repos.StaffRepo staff, Repos.RefreshTokens tokens,
                           PasswordEncoder encoder, OtpService otp, ImageService images, MailService mail,
                           SubscriptionService subscription, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.users = users;
        this.schools = schools;
        this.payments = payments;
        this.audits = audits;
        this.students = students;
        this.staff = staff;
        this.tokens = tokens;
        this.encoder = encoder;
        this.otp = otp;
        this.images = images;
        this.mail = mail;
        this.subscription = subscription;
    }

    private void audit(User actor, String action, String detail) {
        Audit a = new Audit();
        a.actor = actor.username;
        a.action = action;
        a.detail = detail;
        audits.save(a);
    }

    private School school(Long id) {
        return schools.findById(id).filter(s -> !s.deleted).orElseThrow(() -> ApiException.notFound("School"));
    }

    /** billed - paid = balance. A negative balance means paid in advance. */
    private Map<String, Object> billing(School s) {
        LocalDate today = LocalDate.now();
        BigDecimal billed = Calc.nz(s.billedBefore);
        LocalDate nextDue = null;
        if (s.cycleMonths != null) {
            billed = billed.add(s.cycleAmount.multiply(BigDecimal.valueOf(Calc.cyclesStarted(s.planStart, s.cycleMonths, today))));
            nextDue = Calc.nextDue(s.planStart, s.cycleMonths, today);
        }
        BigDecimal paid = payments.findBySchoolId(s.id).stream().map(p -> p.amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cycleMonths", s.cycleMonths);
        m.put("cycleAmount", s.cycleAmount);
        m.put("planStart", s.planStart);
        m.put("billed", Calc.money(billed));
        m.put("paid", Calc.money(paid));
        m.put("balance", Calc.money(billed.subtract(paid)));
        m.put("nextDue", nextDue);
        SubscriptionService.Access a = subscription.access(s);
        m.put("paidUntil", a.paidUntil());          // first day not covered by payments
        m.put("suspendsOn", a.suspendsOn());        // admin is blocked from this day
        m.put("expired", a.expired());
        m.put("accessState", a.state());            // NO_PLAN | FREE | ACTIVE | EXPIRED
        m.put("graceDays", subscription.graceFor(s));
        m.put("graceCustom", s.graceDays != null);
        return m;
    }

    private Map<String, Object> view(School s) {
        User admin = users.findBySchoolId(s.id).orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("school", s);
        m.put("username", admin == null ? null : admin.username);
        m.put("adminEmail", admin == null ? null : admin.email);
        m.put("status", admin == null ? Status.DELETED : admin.status);
        m.put("suspendReason", admin == null ? null : admin.suspendReason);
        m.put("createdAt", s.createdAt);
        m.put("students", students.countBySchoolIdAndActiveTrueAndTcIssuedFalse(s.id));
        m.put("staff", staff.countBySchoolIdAndActiveTrue(s.id));
        m.put("billing", billing(s));
        return m;
    }

    @GetMapping("/schools")
    public List<Map<String, Object>> list() {
        return schools.findByDeletedFalseOrderByNameAsc().stream().map(this::view).toList();
    }

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard() {
        List<School> all = schools.findByDeletedFalseOrderByNameAsc();
        BigDecimal monthly = BigDecimal.ZERO, pending = BigDecimal.ZERO, received = BigDecimal.ZERO;
        long active = 0, studentCount = 0;
        for (School s : all) {
            Map<String, Object> b = billing(s);
            if (s.cycleMonths != null)
                monthly = monthly.add(s.cycleAmount.divide(BigDecimal.valueOf(s.cycleMonths), 2, RoundingMode.HALF_UP));
            pending = pending.add(((BigDecimal) b.get("balance")).max(BigDecimal.ZERO));
            received = received.add((BigDecimal) b.get("paid"));
            if (users.findBySchoolId(s.id).map(u -> u.status == Status.ACTIVE).orElse(false)) active++;
            studentCount += students.countBySchoolIdAndActiveTrueAndTcIssuedFalse(s.id);
        }
        return Map.of("schools", all.size(), "activeAdmins", active, "suspendedAdmins", all.size() - active,
                "students", studentCount, "monthlyRevenue", monthly,
                "yearlyRevenue", monthly.multiply(BigDecimal.valueOf(12)),
                "received", received, "pending", pending);
    }

    /** Computed live: overdue balances and renewals within 7 days. */
    @GetMapping("/notifications")
    public List<Map<String, Object>> notifications() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (School s : schools.findByDeletedFalseOrderByNameAsc()) {
            User adm = users.findBySchoolId(s.id).orElse(null);
            if (adm != null && adm.status == Status.SUSPENDED && SubscriptionService.REASON.equals(adm.suspendReason))
                out.add(note(s, "danger", "Admin suspended automatically: subscription is over"));
            if (s.cycleMonths == null) {
                out.add(note(s, "info", "No subscription plan set. Admin will be suspended on " + subscription.access(s).suspendsOn()));
                continue;
            }
            Map<String, Object> b = billing(s);
            BigDecimal balance = (BigDecimal) b.get("balance");
            LocalDate next = (LocalDate) b.get("nextDue");
            String plan = s.cycleMonths == 12 ? "1 year" : s.cycleMonths + " month";
            if (balance.signum() > 0) out.add(note(s, "danger", "Rs " + balance + " pending (" + plan + " plan)"));
            LocalDate stop = (LocalDate) b.get("suspendsOn");
            long left = stop == null ? Long.MAX_VALUE : ChronoUnit.DAYS.between(LocalDate.now(), stop);
            if (stop != null && left <= 7 && left >= 0 && !Boolean.TRUE.equals(b.get("expired")))
                out.add(note(s, "warning", "Subscription not paid beyond " + b.get("paidUntil") + ". Admin will be suspended on " + stop));
            else if (ChronoUnit.DAYS.between(LocalDate.now(), next) <= 7)
                out.add(note(s, "warning", plan + " period ends in " + ChronoUnit.DAYS.between(LocalDate.now(), next) + " day(s). Next charge on " + next));
        }
        return out;
    }

    private Map<String, Object> note(School s, String level, String message) {
        return Map.of("schoolId", s.id, "school", s.name, "level", level, "message", message);
    }

    @PostMapping("/schools/otp")
    public Map<String, Object> adminOtp(@Valid @RequestBody Dto.AccountOtp in) {
        checkFree(in.username(), in.email());
        String job = otp.send("NEW_ADMIN", in.email(), in.email(), "Verify your school admin email");
        return Map.of("message", "Sending the OTP to " + in.email() + "...", "jobId", job);
    }

    private void checkFree(String username, String email) {
        if (users.existsByUsernameIgnoreCase(username)) throw ApiException.conflict("Username is already taken");
        if (users.existsByEmailIgnoreCase(email)) throw ApiException.conflict("Email already has an account");
    }

    private User newUser(String username, String email, String password, Role role) {
        User u = new User();
        u.username = username;
        u.email = email.toLowerCase();
        u.passwordHash = encoder.encode(password);
        u.role = role;
        return u;
    }

    private void apply(School s, Dto.SchoolInfo in) {
        s.name = in.name();
        s.registrationNo = in.registrationNo();
        s.address = in.address();
        s.phone = in.phone();
        s.email = in.email();
        s.website = in.website();
        s.principalName = in.principalName();
    }

    @PostMapping("/schools")
    @Transactional(noRollbackFor = ApiException.class)
    public Map<String, Object> create(@AuthenticationPrincipal User actor, @Valid @RequestBody Dto.NewAdmin in) {
        checkFree(in.username(), in.email());
        otp.verify("NEW_ADMIN", in.email(), in.otp());
        School s = new School();
        apply(s, in.school());
        schools.save(s);
        User u = newUser(in.username(), in.email(), in.password(), Role.ADMIN);
        u.schoolId = s.id;
        users.save(u);
        audit(actor, "CREATE_ADMIN", s.name + " / " + u.username);
        return view(s);
    }

    @PutMapping("/schools/{id}")
    public Map<String, Object> update(@AuthenticationPrincipal User actor, @PathVariable Long id,
                                      @Valid @RequestBody Dto.SchoolInfo in) {
        School s = school(id);
        apply(s, in);
        schools.save(s);
        audit(actor, "UPDATE_SCHOOL", s.name);
        return view(s);
    }

    @PostMapping("/schools/{id}/logo")
    public Map<String, Object> logo(@PathVariable Long id, @RequestParam("file") MultipartFile file) {
        School s = school(id);
        String old = s.logoUrl;
        s.logoUrl = images.upload(file, "school-" + id);
        schools.save(s);
        images.delete(old);
        return view(s);
    }

    @DeleteMapping("/schools/{id}/logo")
    public Map<String, Object> removeLogo(@PathVariable Long id) {
        School s = school(id);
        String old = s.logoUrl;
        s.logoUrl = null;
        schools.save(s);
        images.delete(old);
        return view(s);
    }

    @PostMapping("/schools/{id}/status")
    public Map<String, Object> status(@AuthenticationPrincipal User actor, @PathVariable Long id, @RequestBody Dto.Suspend in) {
        School s = school(id);
        User u = users.findBySchoolId(id).orElseThrow(() -> ApiException.notFound("Admin"));
        if (!in.suspended() && subscription.access(s).expired())
            throw ApiException.bad(s.cycleMonths == null
                    ? "This school has no subscription plan and the free days are over. Set a plan and record a payment first (Subscription button), the account then opens by itself"
                    : "Subscription time is over. Record a payment, or give more grace days in the Subscription window. The account then opens by itself");
        u.status = in.suspended() ? Status.SUSPENDED : Status.ACTIVE;
        u.suspendReason = in.suspended() ? "MANUAL" : null;
        u.tokenVersion++;
        users.save(u);
        if (in.suspended()) tokens.deleteAll(tokens.findByUserId(u.id));
        audit(actor, in.suspended() ? "SUSPEND_ADMIN" : "ACTIVATE_ADMIN", s.name);
        return view(s);
    }

    /** Soft delete: the login is removed and the school is hidden, but records stay in the database. */
    @DeleteMapping("/schools/{id}")
    @Transactional
    public Map<String, String> delete(@AuthenticationPrincipal User actor, @PathVariable Long id) {
        if (!actor.owner) throw ApiException.forbidden("Only the owner can delete or hide a school");
        School s = school(id);
        users.findBySchoolId(id).ifPresent(u -> {
            tokens.deleteAll(tokens.findByUserId(u.id));
            users.delete(u);
        });
        s.deleted = true;
        schools.save(s);
        audit(actor, "DELETE_ADMIN", s.name);
        return Map.of("message", "Admin account deleted");
    }

    /** Tables that hold one school's data. Children first. Every one has a school_id column. */
    private static final List<String> SCHOOL_TABLES = List.of("marks", "fee_receipts", "salary_slips", "exams", "subjects",
            "students", "staff", "classes", "expenses", "academic_sessions", "student_history", "tc_records", "subscription_payments");

    /**
     * Deletes the school and EVERYTHING of it from the database: admin login, students, staff, classes, exams, marks,
     * fees, salaries, expenses, sessions, payments and the pictures. It cannot be undone. The school name must be typed to confirm.
     */
    @DeleteMapping("/schools/{id}/permanent")
    @Transactional
    public Map<String, String> deleteForever(@AuthenticationPrincipal User actor, @PathVariable Long id, @RequestParam String confirmName) {
        if (!actor.owner) throw ApiException.forbidden("Only the owner can delete a school");
        School s = schools.findById(id).orElseThrow(() -> ApiException.notFound("School"));
        if (confirmName == null || !confirmName.trim().equalsIgnoreCase(s.name.trim()))
            throw ApiException.bad("Type the school name exactly to delete it");
        List<String> pictures = new ArrayList<>();
        pictures.add(s.logoUrl);
        students.findBySchoolId(id).forEach(x -> { pictures.add(x.photoUrl); pictures.add(x.fatherPhotoUrl); pictures.add(x.motherPhotoUrl); });
        staff.findBySchoolId(id).forEach(x -> pictures.add(x.photoUrl));
        users.findBySchoolId(id).ifPresent(u -> {
            tokens.deleteAll(tokens.findByUserId(u.id));
            users.delete(u);
        });
        users.flush();
        for (String table : SCHOOL_TABLES) jdbc.update("delete from " + table + " where school_id = ?", id);
        schools.delete(s);
        audit(actor, "DELETE_SCHOOL_FOREVER", s.name);
        pictures.stream().filter(Objects::nonNull).forEach(images::delete);   // after the database is done; a failure here only leaves a picture behind
        return Map.of("message", "School and all its data were deleted from the database");
    }

    @PutMapping("/schools/{id}/subscription")
    public Map<String, Object> plan(@AuthenticationPrincipal User actor, @PathVariable Long id, @Valid @RequestBody Dto.Plan in) {
        School s = school(id);
        if (!List.of(1, 3, 6, 12).contains(in.cycleMonths())) throw ApiException.bad("Plan must be 1, 3, 6 or 12 months");
        if (in.keepOldCharges() && s.cycleMonths != null) {
            if (in.startDate().isBefore(s.planStart)) throw ApiException.bad("New start date is before the old plan start");
            long old = Calc.cyclesStarted(s.planStart, s.cycleMonths, in.startDate().minusDays(1));
            s.billedBefore = Calc.nz(s.billedBefore).add(s.cycleAmount.multiply(BigDecimal.valueOf(old)));
        } else {
            s.billedBefore = BigDecimal.ZERO;
        }
        s.cycleMonths = in.cycleMonths();
        s.cycleAmount = in.amount();
        s.planStart = in.startDate();
        s.graceDays = in.graceDays();
        schools.save(s);
        audit(actor, "SET_PLAN", s.name + ": " + in.cycleMonths() + " months, Rs " + in.amount());
        subscription.enforce(s);
        return view(s);
    }

    @GetMapping("/schools/{id}/payments")
    public List<Payment> paymentList(@PathVariable Long id) { return payments.findBySchoolId(school(id).id); }

    @PostMapping("/schools/{id}/payments")
    public Map<String, Object> pay(@AuthenticationPrincipal User actor, @PathVariable Long id, @Valid @RequestBody Dto.PaymentIn in) {
        School s = school(id);
        Payment p = new Payment();
        p.schoolId = id;
        p.amount = in.amount();
        p.paidOn = in.paidOn();
        p.mode = in.mode();
        p.note = in.note();
        payments.save(p);
        audit(actor, "SUBSCRIPTION_PAYMENT", s.name + ": Rs " + in.amount());
        subscription.enforce(s);
        return view(s);
    }

    /** Emails the school a reminder with the pending amount. */
    @PostMapping("/schools/{id}/remind")
    public Map<String, Object> remind(@PathVariable Long id) {
        School s = school(id);
        Map<String, Object> b = billing(s);
        BigDecimal balance = (BigDecimal) b.get("balance");
        if (balance.signum() <= 0) throw ApiException.bad("Nothing is pending for this school");
        String job = mail.sendAsync("Reminder sent to " + s.email, null, null, null, s.email, ownerEmail,
                "Subscription payment reminder", "Payment reminder",
                "<p>Dear " + MailService.esc(s.name) + ",</p><p>Your pending subscription amount is <b>Rs "
                        + balance + "</b>.</p>", null, null);
        return Map.of("message", "Sending the reminder to " + s.email + "...", "jobId", job);
    }

    @GetMapping("/audit")
    public List<Audit> auditLog() { return audits.findTop200ByOrderByIdDesc(); }

    // ---- superadmin accounts: owner only (enforced in SecurityConfig) ----

    @GetMapping("/superadmins")
    public List<User> superadmins() { return users.findByRole(Role.SUPERADMIN); }

    @PostMapping("/superadmins/otp")
    public Map<String, Object> superOtp(@Valid @RequestBody Dto.AccountOtp in) {
        checkLimit();
        checkFree(in.username(), in.email());
        String job = otp.send("NEW_SUPER", in.email(), ownerEmail, "Create superadmin " + in.username() + " (" + in.email() + ")");
        return Map.of("message", "Sending the OTP to " + ownerEmail + "...", "jobId", job);
    }

    private void checkLimit() {
        if (users.countByRole(Role.SUPERADMIN) >= maxSuperadmins)
            throw ApiException.bad("Maximum " + maxSuperadmins + " superadmin accounts allowed (including the owner)");
    }

    @PostMapping("/superadmins")
    public synchronized User createSuper(@AuthenticationPrincipal User actor, @Valid @RequestBody Dto.NewSuperadmin in) {
        checkLimit();
        checkFree(in.username(), in.email());
        otp.verify("NEW_SUPER", in.email(), in.otp());
        User u = users.save(newUser(in.username(), in.email(), in.password(), Role.SUPERADMIN));
        audit(actor, "CREATE_SUPERADMIN", u.username);
        return u;
    }

    @DeleteMapping("/superadmins/{id}")
    public Map<String, String> deleteSuper(@AuthenticationPrincipal User actor, @PathVariable Long id) {
        User u = users.findById(id).filter(x -> x.role == Role.SUPERADMIN)
                .orElseThrow(() -> ApiException.notFound("Superadmin"));
        if (u.owner || u.email.equalsIgnoreCase(ownerEmail)) throw ApiException.forbidden("The owner account cannot be deleted");
        tokens.deleteAll(tokens.findByUserId(u.id));
        users.delete(u);
        audit(actor, "DELETE_SUPERADMIN", u.username);
        return Map.of("message", "Superadmin deleted");
    }
}
