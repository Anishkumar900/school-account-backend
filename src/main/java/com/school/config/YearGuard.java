package com.school.config;

import com.school.service.ApiException;
import com.school.service.YearService;
import com.school.web.Tenant;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** While an old session is on screen nothing can be changed (emailing documents is still allowed). */
@Configuration
public class YearGuard implements WebMvcConfigurer, HandlerInterceptor {
    private final Tenant tenant;
    private final YearService years;

    public YearGuard(Tenant tenant, YearService years) {
        this.tenant = tenant;
        this.years = years;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/school/**")
                .excludePathPatterns("/api/school/documents/**", "/api/school/email/**", "/api/school/sessions/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        String m = req.getMethod();
        if (!m.equals("GET") && !m.equals("OPTIONS") && !m.equals("HEAD") && years.selected() != null && years.past(tenant.id()))
            throw ApiException.conflict("You are viewing an old session. Choose \"Latest\" at the top to make changes");
        return true;
    }
}
