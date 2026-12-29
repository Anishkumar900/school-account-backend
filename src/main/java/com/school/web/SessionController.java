package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.ApiException;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.*;

/**
 * Academic sessions of one school (April to March, e.g. 2026-2027).
 * The current session and the next one are created by themselves, so when 2026-2027 ends, 2027-2028 is already there.
 * The admin can add any other session (older or newer) and delete the ones that are not needed. Deleting removes the row from the database.
 */
@RestController
@RequestMapping("/api/school/sessions")
public class SessionController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    private final Tenant tenant;
    private final Repos.Sessions sessions;
    private final Repos.Students students;
    private final Repos.Exams exams;
    private final Repos.Expenses expenses;

    public SessionController(Tenant tenant, Repos.Sessions sessions, Repos.Students students, Repos.Exams exams, Repos.Expenses expenses) {
        this.tenant = tenant;
        this.sessions = sessions;
        this.students = students;
        this.exams = exams;
        this.expenses = expenses;
    }

    static String name(int startYear) { return startYear + "-" + (startYear + 1); }

    private static boolean valid(String n) {
        if (n == null || !n.matches("^\\d{4}-\\d{4}$")) return false;
        int a = Integer.parseInt(n.substring(0, 4)), b = Integer.parseInt(n.substring(5));
        return b == a + 1 && a >= 2000 && a <= 2100;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        Long sid = tenant.id();
        int nowYear = Integer.parseInt(ExpenseController.sessionOf(LocalDate.now()).substring(0, 4));
        String current = name(nowYear);
        // only the school admin and the owner write; a superadmin who is only looking does not create rows
        if (tenant.user().role == Role.ADMIN || tenant.user().owner) {
            for (String n : List.of(current, name(nowYear + 1)))
                if (!sessions.existsBySchoolIdAndName(sid, n)) save(sid, n);
        }
        Map<String, Long> saved = new TreeMap<>(Comparator.reverseOrder());
        sessions.findBySchoolId(sid).forEach(x -> saved.put(x.name, x.id));
        Set<String> used = new HashSet<>();
        students.findBySchoolId(sid).forEach(x -> { if (valid(x.session)) used.add(x.session); });
        exams.findBySchoolId(sid).forEach(x -> { if (valid(x.session)) used.add(x.session); });
        expenses.findBySchoolId(sid).forEach(x -> { if (valid(x.session)) used.add(x.session); });
        Map<String, Long> all = new TreeMap<>(Comparator.reverseOrder());
        all.putAll(saved);
        used.forEach(u -> all.putIfAbsent(u, null));
        all.putIfAbsent(current, null);
        List<Map<String, Object>> out = new ArrayList<>();
        all.forEach((n, id) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", n);
            m.put("current", n.equals(current));
            m.put("inUse", used.contains(n));
            out.add(m);
        });
        return out;
    }

    private AcademicSession save(Long sid, String n) {
        AcademicSession s = new AcademicSession();
        s.schoolId = sid;
        s.name = n;
        return sessions.save(s);
    }

    @PostMapping
    public Map<String, Object> add(@Valid @RequestBody Dto.SessionIn in) {
        String n = in.name().trim();
        if (!valid(n)) throw ApiException.bad("A session runs from April to March, like 2027-2028 (second year = first year + 1)");
        if (sessions.existsBySchoolIdAndName(tenant.id(), n)) throw ApiException.conflict("Session " + n + " is already added");
        AcademicSession s = save(tenant.id(), n);
        return Map.of("id", s.id, "name", s.name);
    }

    @DeleteMapping("/{id}")
    public Map<String, String> delete(@PathVariable Long id) {
        AcademicSession s = sessions.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Session"));
        sessions.delete(s);
        return Map.of("message", "Session " + s.name + " deleted");
    }
}
