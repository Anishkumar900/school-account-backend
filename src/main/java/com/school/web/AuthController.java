package com.school.web;

import com.school.config.SecurityConfig;
import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.ApiException;
import com.school.service.CryptoService;
import com.school.service.MailJobs;
import com.school.service.OtpService;
import com.school.service.SubscriptionService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final Repos.Users users;
    private final Repos.RefreshTokens tokens;
    private final Repos.Schools schools;
    private final PasswordEncoder encoder;
    private final OtpService otp;
    private final MailJobs jobs;
    private final CryptoService crypto;
    private final SecurityConfig jwt;
    private final SubscriptionService subscription;
    @Value("${app.refresh-days}") private long refreshDays;
    @Value("${app.owner-email}") private String ownerEmail;
    @Value("${app.login.max-attempts:5}") private int maxLoginAttempts;
    @Value("${app.login.lock-minutes:15}") private long lockMinutes;

    public AuthController(Repos.Users users, Repos.RefreshTokens tokens, Repos.Schools schools, PasswordEncoder encoder,
                          OtpService otp, CryptoService crypto, SecurityConfig jwt,
                          SubscriptionService subscription, MailJobs jobs) {
        this.users = users;
        this.jobs = jobs;
        this.tokens = tokens;
        this.schools = schools;
        this.encoder = encoder;
        this.otp = otp;
        this.crypto = crypto;
        this.jwt = jwt;
        this.subscription = subscription;
    }

    /** One login box for every role. The owner also needs an OTP. */
    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody Dto.Login in) {
        User u = checkPassword(in.username(), in.password());
        if (u.owner) {
            String job = otp.send("LOGIN", u.email, u.email, "Superadmin login");
            return Map.of("otpRequired", true, "otpMinutes", otp.validMinutes(), "jobId", job, "message", "Sending the OTP to " + u.email + "...");
        }
        return session(u);
    }

    @PostMapping("/login/verify")
    public Map<String, Object> verify(@Valid @RequestBody Dto.LoginOtp in) {
        User u = checkPassword(in.username(), in.password());
        otp.verify("LOGIN", u.email, in.otp());
        return session(u);
    }

    /** Too many wrong passwords lock the account for a while. Both numbers come from .env (LOGIN_MAX_ATTEMPTS, LOGIN_LOCK_MINUTES). */
    private User checkPassword(String username, String password) {
        User u = find(username);
        if (u == null) throw ApiException.unauthorized("Wrong username or password");
        if (u.lockedUntil != null && u.lockedUntil.isAfter(Instant.now()))
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Account locked after wrong attempts. Try after " + Math.max(1, lockMinutes) + " minutes");
        if (!encoder.matches(password, u.passwordHash)) {
            if (++u.failedLogins >= Math.max(1, maxLoginAttempts)) {
                u.lockedUntil = Instant.now().plusSeconds(Math.max(1, lockMinutes) * 60);
                u.failedLogins = 0;
            }
            users.save(u);
            throw ApiException.unauthorized("Wrong username or password");
        }
        if (u.role == Role.ADMIN && u.schoolId != null) {
            // check the subscription right now, so expiry is blocked even between two scheduled runs
            schools.findById(u.schoolId).filter(sc -> !sc.deleted).ifPresent(subscription::enforce);
            u = users.findById(u.id).orElse(u);
        }
        if (u.status == Status.SUSPENDED) {
            if (SubscriptionService.REASON.equals(u.suspendReason))
                throw ApiException.forbidden("Subscription is over. Please contact the superadmin to renew");
            throw ApiException.forbidden("Account suspended. Contact the superadmin");
        }
        if (u.status == Status.DELETED) throw ApiException.unauthorized("Wrong username or password");
        u.failedLogins = 0;
        u.lockedUntil = null;
        return users.save(u);
    }

    private User find(String name) {
        return users.findByUsernameIgnoreCaseOrEmailIgnoreCase(name.trim(), name.trim()).orElse(null);
    }

    private Map<String, Object> session(User u) {
        String refresh = crypto.randomToken();
        saveRefresh(u.id, refresh, Instant.now().plusSeconds(refreshDays * 86400));
        return Map.of("accessToken", jwt.accessToken(u), "refreshToken", refresh, "user", profile(u));
    }

    private void saveRefresh(Long userId, String raw, Instant expires) {
        RefreshToken t = new RefreshToken();
        t.userId = userId;
        t.tokenHash = crypto.sha256(raw);
        t.expiresAt = expires;
        tokens.save(t);
    }

    /** Rotates the refresh token. The 15 day limit counts from login and is not extended. */
    @PostMapping("/refresh")
    public Map<String, Object> refresh(@Valid @RequestBody Dto.Refresh in) {
        RefreshToken t = tokens.findByTokenHash(crypto.sha256(in.refreshToken()))
                .orElseThrow(() -> ApiException.unauthorized("Please log in again"));
        tokens.delete(t);
        User u = users.findById(t.userId).orElse(null);
        if (t.expiresAt.isBefore(Instant.now()) || u == null || u.status != Status.ACTIVE)
            throw ApiException.unauthorized("Session expired. Please log in again");
        String next = crypto.randomToken();
        saveRefresh(u.id, next, t.expiresAt);
        return Map.of("accessToken", jwt.accessToken(u), "refreshToken", next, "user", profile(u));
    }

    @PostMapping("/logout")
    public Map<String, String> logout(@Valid @RequestBody Dto.Refresh in) {
        tokens.findByTokenHash(crypto.sha256(in.refreshToken())).ifPresent(tokens::delete);
        return Map.of("message", "Logged out");
    }

    /** Reset codes go to the email of the account itself (a superadmin gets it on their own email, not the owner's). */
    @PostMapping("/forgot")
    public Map<String, Object> forgot(@Valid @RequestBody Dto.Forgot in) {
        User u = find(in.username());
        String job;
        if (u != null && u.status == Status.ACTIVE) {
            job = otp.send("RESET", u.email, u.email, "Password reset for " + u.username);
        } else {
            job = jobs.finished("If the account exists, an OTP has been sent");   // same answer, nothing revealed
        }
        return Map.of("message", "If the account exists, an OTP is being sent", "jobId", job);
    }

    @PostMapping("/reset")
    public Map<String, String> reset(@Valid @RequestBody Dto.Reset in) {
        User u = find(in.username());
        if (u == null || u.status != Status.ACTIVE) throw ApiException.bad("Wrong OTP");
        otp.verify("RESET", u.email, in.otp());
        setPassword(u, in.newPassword());
        return Map.of("message", "Password changed. Please log in");
    }

    @PostMapping("/password/otp")
    public Map<String, Object> changeOtp(@AuthenticationPrincipal User u) {
        String job = otp.send("CHANGE", u.email, u.email, "Change password for " + u.username);
        return Map.of("message", "Sending the OTP to " + u.email + "...", "jobId", job);
    }

    @PostMapping("/password/change")
    public Map<String, String> change(@AuthenticationPrincipal User u, @Valid @RequestBody Dto.ChangePassword in) {
        if (!encoder.matches(in.currentPassword(), u.passwordHash)) throw ApiException.bad("Current password is wrong");
        otp.verify("CHANGE", u.email, in.otp());
        setPassword(u, in.newPassword());
        return Map.of("message", "Password changed. Please log in again");
    }

    private void setPassword(User u, String password) {
        u.passwordHash = encoder.encode(password);
        u.tokenVersion++;
        u.failedLogins = 0;
        u.lockedUntil = null;
        users.save(u);
        tokens.deleteAll(tokens.findByUserId(u.id));
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal User u) { return profile(u); }

    private Map<String, Object> profile(User u) {
        Map<String, Object> m = new HashMap<>();
        m.put("username", u.username);
        m.put("email", u.email);
        m.put("role", u.role);
        m.put("owner", u.owner);
        m.put("schoolId", u.schoolId);
        if (u.schoolId != null) schools.findById(u.schoolId).ifPresent(s -> m.put("schoolName", s.name));
        return m;
    }
}
