package com.school.config;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.web.Dto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/** Creates the owner superadmin on first start. */
@Component
public class Bootstrap implements CommandLineRunner {
    private final Repos.Users users;
    private final PasswordEncoder encoder;
    @Value("${app.owner-email}") private String email;
    @Value("${app.owner-initial-password}") private String password;

    public Bootstrap(Repos.Users users, PasswordEncoder encoder) {
        this.users = users;
        this.encoder = encoder;
    }

    @Override
    public void run(String... args) {
        User u = users.findByUsernameIgnoreCaseOrEmailIgnoreCase(email, email).orElse(null);
        // OWNER_EMAIL changed in .env: the old owner loses owner rights
        users.findByRole(Role.SUPERADMIN).stream()
                .filter(x -> x.owner && !x.email.equalsIgnoreCase(email))
                .forEach(x -> { x.owner = false; users.save(x); });
        if (u == null) {
            if (!password.matches(Dto.PASSWORD))
                throw new IllegalStateException("OWNER_INITIAL_PASSWORD: " + Dto.PASSWORD_MESSAGE);
            u = new User();
            u.username = email.toLowerCase();
            u.email = email.toLowerCase();
            u.passwordHash = encoder.encode(password);
        }
        if (u.role == Role.ADMIN) throw new IllegalStateException("OWNER_EMAIL already belongs to a school admin");
        u.role = Role.SUPERADMIN;
        u.owner = true;
        u.status = Status.ACTIVE;
        users.save(u);
    }
}
