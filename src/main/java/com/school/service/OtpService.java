package com.school.service;

import com.school.model.Models.Otp;
import com.school.model.Repos;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import java.security.SecureRandom;
import java.time.Instant;

/** 6 digit, hashed, single use. Valid time, resend gap and number of tries come from .env (OTP_VALID_MINUTES, OTP_RESEND_SECONDS, OTP_MAX_ATTEMPTS). */
@Service
public class OtpService {
    private final Repos.Otps otps;
    private final PasswordEncoder encoder;
    private final MailService mail;
    private final SecureRandom random = new SecureRandom();
    private final int validMinutes;
    private final int resendSeconds;
    private final int maxAttempts;

    public OtpService(Repos.Otps otps, PasswordEncoder encoder, MailService mail,
                      @Value("${app.otp.valid-minutes:5}") int validMinutes,
                      @Value("${app.otp.resend-seconds:60}") int resendSeconds,
                      @Value("${app.otp.max-attempts:5}") int maxAttempts) {
        this.otps = otps;
        this.encoder = encoder;
        this.mail = mail;
        this.validMinutes = Math.max(1, validMinutes);
        this.resendSeconds = Math.max(0, resendSeconds);
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    public int validMinutes() { return validMinutes; }

    /**
     * Saves the code first, then emails it in the background. Returns a job id at once, so nobody waits for the mail service.
     * If the email fails, the resend gap is lifted so they can try again at once.
     */
    public String send(String purpose, String subject, String toEmail, String purposeText) {
        String key = subject.toLowerCase();
        Otp o = otps.findByPurposeAndSubject(purpose, key).orElseGet(Otp::new);
        if (o.sentAt != null && o.sentAt.plusSeconds(resendSeconds).isAfter(Instant.now()))
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Please wait " + resendSeconds + " seconds before asking for another OTP");
        String code = String.format("%06d", random.nextInt(1_000_000));
        o.purpose = purpose;
        o.subject = key;
        o.codeHash = encoder.encode(code);
        o.expiresAt = Instant.now().plusSeconds(validMinutes * 60L);
        o.sentAt = Instant.now();
        o.attempts = 0;
        otps.save(o);
        return mail.sendOtp(toEmail, purposeText, code, validMinutes, () -> otps.findByPurposeAndSubject(purpose, key).ifPresent(x -> {
            x.sentAt = null;
            otps.save(x);
        }));
    }

    /** Not @Transactional on purpose: a wrong attempt must stay counted even though we throw. */
    public void verify(String purpose, String subject, String code) {
        Otp o = otps.findByPurposeAndSubject(purpose, subject.toLowerCase())
                .orElseThrow(() -> ApiException.bad("Request an OTP first"));
        if (o.expiresAt.isBefore(Instant.now())) throw ApiException.bad("OTP expired. Request a new one");
        if (o.attempts >= maxAttempts) throw ApiException.bad("Too many wrong attempts. Request a new OTP");
        if (code == null || !encoder.matches(code, o.codeHash)) {
            o.attempts++;
            otps.save(o);
            throw ApiException.bad("Wrong OTP. " + (maxAttempts - o.attempts) + " attempts left");
        }
        otps.delete(o);
    }
}
