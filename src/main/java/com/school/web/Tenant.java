package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Which school is this request about?
 * Admin: always their own. Superadmin (read only): the X-School-Id header.
 */
@Component
public class Tenant {
    private final HttpServletRequest request;
    private final Repos.Schools schools;

    public Tenant(HttpServletRequest request, Repos.Schools schools) {
        this.request = request;
        this.schools = schools;
    }

    public User user() { return (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal(); }

    public Long id() {
        User u = user();
        if (u.role == Role.ADMIN) return u.schoolId;
        try { return Long.valueOf(request.getHeader("X-School-Id")); }
        catch (NumberFormatException e) { throw ApiException.bad("Select a school first"); }
    }

    public School school() {
        return schools.findById(id()).filter(s -> !s.deleted).orElseThrow(() -> ApiException.notFound("School"));
    }
}
