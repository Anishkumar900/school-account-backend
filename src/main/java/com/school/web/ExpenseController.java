package com.school.web;

import com.school.model.Models.Expense;
import com.school.model.Repos;
import com.school.service.ApiException;
import com.school.service.Calc;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/** Extra school expenses: bus fuel, maintenance, electricity and so on. */
@RestController
@RequestMapping("/api/school/expenses")
public class ExpenseController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    private final Tenant tenant;
    private final Repos.Expenses repo;

    public ExpenseController(Tenant tenant, Repos.Expenses repo) {
        this.tenant = tenant;
        this.repo = repo;
    }

    /** Academic year runs April to March: 12 Dec 2026 and 10 Feb 2027 are both session 2026-2027. */
    static String sessionOf(LocalDate d) {
        int start = d.getMonthValue() >= 4 ? d.getYear() : d.getYear() - 1;
        return start + "-" + (start + 1);
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private Expense fill(Expense e, Dto.ExpenseIn in) {
        e.category = in.category().trim();
        e.title = in.title().trim();
        e.amount = Calc.money(in.amount());
        e.expenseDate = in.expenseDate();
        e.expenseMonth = in.expenseDate().toString().substring(0, 7);
        e.session = sessionOf(in.expenseDate());
        e.vendor = clean(in.vendor());
        e.billNo = clean(in.billNo());
        e.mode = in.mode();
        e.remark = clean(in.remark());
        return e;
    }

    /** All expenses, newest first. Filters are optional: session (2026-2027), month (2026-12), category. */
    @GetMapping
    public List<Expense> list(@RequestParam(required = false) String session, @RequestParam(required = false) String month,
                              @RequestParam(required = false) String category) {
        return repo.findBySchoolIdOrderByExpenseDateDescIdDesc(tenant.id()).stream()
                .filter(e -> session == null || session.isBlank() ? years.selected() == null || years.selected().equals(e.session) : session.equals(e.session))
                .filter(e -> month == null || month.isBlank() || month.equals(e.expenseMonth))
                .filter(e -> category == null || category.isBlank() || category.equals(e.category))
                .toList();
    }

    /**
     * Totals for the report cards: this session, this month, today, plus the breakdown by session (yearly),
     * by month and by category for the chosen session, and by day for the chosen month.
     */
    @GetMapping("/summary")
    public Map<String, Object> summary(@RequestParam(required = false) String session, @RequestParam(required = false) String month) {
        List<Expense> all = repo.findBySchoolIdOrderByExpenseDateDescIdDesc(tenant.id());
        LocalDate now = LocalDate.now();
        String curSession = sessionOf(now), curMonth = now.toString().substring(0, 7);
        String sel = session == null || session.isBlank() ? curSession : session;
        List<Expense> inSession = all.stream().filter(e -> sel.equals(e.session)).toList();
        String selMonth = month == null || month.isBlank() ? null : month;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("session", sel);
        out.put("today", sum(all.stream().filter(e -> now.equals(e.expenseDate)).toList()));
        out.put("thisMonth", sum(all.stream().filter(e -> curMonth.equals(e.expenseMonth)).toList()));
        out.put("thisSession", sum(all.stream().filter(e -> curSession.equals(e.session)).toList()));
        out.put("selectedTotal", sum(inSession));
        out.put("selectedCount", inSession.size());
        out.put("bySession", group(all, e -> e.session, true));
        out.put("byMonth", group(inSession, e -> e.expenseMonth, false));
        out.put("byCategory", group(inSession, e -> e.category, true));
        out.put("byDay", selMonth == null ? List.of()
                : group(inSession.stream().filter(e -> selMonth.equals(e.expenseMonth)).toList(), e -> e.expenseDate.toString(), false));
        return out;
    }

    private static BigDecimal sum(List<Expense> l) {
        return Calc.money(l.stream().map(e -> e.amount).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    /** [{key, total, count}] sorted by key, or by biggest total first. */
    private static List<Map<String, Object>> group(List<Expense> l, java.util.function.Function<Expense, String> key, boolean biggestFirst) {
        Map<String, List<Expense>> g = l.stream().collect(Collectors.groupingBy(key, TreeMap::new, Collectors.toList()));
        List<Map<String, Object>> rows = new ArrayList<>();
        g.forEach((k, v) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", k);
            m.put("total", sum(v));
            m.put("count", v.size());
            rows.add(m);
        });
        if (biggestFirst) rows.sort((a, b) -> ((BigDecimal) b.get("total")).compareTo((BigDecimal) a.get("total")));
        return rows;
    }

    @PostMapping
    public Expense add(@Valid @RequestBody Dto.ExpenseIn in) {
        Expense e = fill(new Expense(), in);
        e.schoolId = tenant.id();
        return repo.save(e);
    }

    @PutMapping("/{id}")
    public Expense update(@PathVariable Long id, @Valid @RequestBody Dto.ExpenseIn in) {
        return repo.save(fill(repo.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Expense")), in));
    }

    @DeleteMapping("/{id}")
    public Map<String, String> delete(@PathVariable Long id) {
        repo.delete(repo.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Expense")));
        return Map.of("message", "Expense deleted");
    }
}
