package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.Calc;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;

/**
 * Money in, money out and profit for one session (April to March), with an optional month filter.
 * Money in  = fee payments received (by the date paid).
 * Money out = salaries paid (by the date paid) + extra expenses (by their date).
 * Profit    = money in - money out.
 */
@RestController
@RequestMapping("/api/school/reports")
public class ReportController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    private final Tenant tenant;
    private final Repos.FeeReceipts receipts;
    private final Repos.SalarySlips slips;
    private final Repos.Expenses expenses;
    private final Repos.Students students;
    private final Repos.StaffRepo staff;
    private final Repos.Classes classes;

    public ReportController(Tenant tenant, Repos.FeeReceipts receipts, Repos.SalarySlips slips, Repos.Expenses expenses,
                            Repos.Students students, Repos.StaffRepo staff, Repos.Classes classes) {
        this.tenant = tenant;
        this.receipts = receipts;
        this.slips = slips;
        this.expenses = expenses;
        this.students = students;
        this.staff = staff;
        this.classes = classes;
    }

    private static String ym(LocalDate d) { return d == null ? null : d.toString().substring(0, 7); }

    /** The 12 months of a session, e.g. 2026-2027 -> 2026-04 ... 2027-03. */
    private static List<String> monthsOf(String session) {
        int y = Integer.parseInt(session.substring(0, 4));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            int m = 4 + i;
            out.add(m <= 12 ? String.format("%d-%02d", y, m) : String.format("%d-%02d", y + 1, m - 12));
        }
        return out;
    }

    private static BigDecimal add(Map<String, BigDecimal> map, String key, BigDecimal v) {
        return map.merge(key, Calc.nz(v), BigDecimal::add);
    }

    private static List<Map<String, Object>> rows(Map<String, BigDecimal> m) {
        List<Map<String, Object>> out = new ArrayList<>();
        m.entrySet().stream().sorted((a, b) -> b.getValue().compareTo(a.getValue())).forEach(e -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("key", e.getKey());
            r.put("total", Calc.money(e.getValue()));
            out.add(r);
        });
        return out;
    }

    /**
     * Every fee payment received between two dates (both included), newest first, for the Fee reports screen.
     * The screen groups these rows by day, month, class, student or payment type, so one list is enough.
     * from / to are yyyy-MM-dd; a missing end means "no limit" on that side.
     */
    @GetMapping("/fees")
    public Map<String, Object> feeCollection(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                             @RequestParam(required = false) Long classId) {
        Long sid = tenant.id();
        LocalDate a = parseDate(from, "From date"), b = parseDate(to, "To date");
        String chosen = years.selected();
        if (a != null && b != null && a.isAfter(b)) throw com.school.service.ApiException.bad("From date must not be after To date");

        Map<Long, Student> studentById = new HashMap<>();
        students.findBySchoolId(sid).forEach(s -> studentById.put(s.id, years.view(s, years.selected())));
        Map<Long, String> className = new HashMap<>();
        classes.findBySchoolId(sid).forEach(c -> className.put(c.id, c.name + " - " + c.section));

        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO, discount = BigDecimal.ZERO;
        List<FeeReceipt> list = new ArrayList<>(receipts.findBySchoolId(sid));
        list.sort((x, y) -> {   // newest date first, then newest receipt first
            int c = y.paidOn == null || x.paidOn == null ? 0 : y.paidOn.compareTo(x.paidOn);
            return c != 0 ? c : Long.compare(y.id == null ? 0 : y.id, x.id == null ? 0 : x.id);
        });
        for (FeeReceipt r : list) {
            if (r.paidOn == null || (chosen != null && !chosen.equals(com.school.service.YearService.of(r.paidOn))) || (a != null && r.paidOn.isBefore(a)) || (b != null && r.paidOn.isAfter(b))) continue;
            Student s = studentById.get(r.studentId);
            if (classId != null && (s == null || !classId.equals(s.classId))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id);
            m.put("receiptNo", "R-" + sid + "-" + r.id);
            m.put("paidOn", r.paidOn.toString());
            m.put("studentId", r.studentId);
            m.put("name", s == null ? "Deleted student" : s.name);
            m.put("admissionNo", s == null ? "" : s.admissionNo);
            m.put("classId", s == null ? null : s.classId);
            m.put("className", s == null ? "No class" : className.getOrDefault(s.classId, "No class"));
            m.put("fromMonth", r.fromMonth);
            m.put("toMonth", r.toMonth);
            m.put("monthsAmount", Calc.money(Calc.nz(r.monthsAmount)));
            m.put("extrasAmount", Calc.money(Calc.nz(r.extrasAmount)));
            m.put("discount", Calc.money(Calc.nz(r.discount)));
            m.put("paid", Calc.money(Calc.nz(r.paid)));
            m.put("duesAfter", Calc.money(Calc.nz(r.duesAfter)));
            m.put("mode", r.mode == null || r.mode.isBlank() ? "Other" : r.mode);
            m.put("remark", r.remark);
            m.put("paymentReason", r.paymentReason);
            rows.add(m);
            total = total.add(Calc.nz(r.paid));
            discount = discount.add(Calc.nz(r.discount));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", a == null ? null : a.toString());
        out.put("to", b == null ? null : b.toString());
        out.put("count", rows.size());
        out.put("total", Calc.money(total));
        out.put("discount", Calc.money(discount));
        out.put("rows", rows);
        return out;
    }

    private static LocalDate parseDate(String v, String label) {
        if (v == null || v.isBlank()) return null;
        try { return LocalDate.parse(v); }
        catch (java.time.format.DateTimeParseException e) { throw com.school.service.ApiException.bad(label + " must look like 2026-12-31"); }
    }

    @GetMapping
    public Map<String, Object> report(@RequestParam(required = false) String session, @RequestParam(required = false) String month) {
        Long sid = tenant.id();
        String sel = session == null || session.isBlank() ? ExpenseController.sessionOf(LocalDate.now()) : session;
        if (!sel.matches("^\\d{4}-\\d{4}$")) throw com.school.service.ApiException.bad("Session must look like 2026-2027");
        String only = month == null || month.isBlank() ? null : month;
        List<String> months = monthsOf(sel);

        Map<String, BigDecimal> in = new LinkedHashMap<>(), sal = new LinkedHashMap<>(), exp = new LinkedHashMap<>();
        Map<String, Integer> added = new LinkedHashMap<>(), left = new LinkedHashMap<>();
        months.forEach(m -> { in.put(m, BigDecimal.ZERO); sal.put(m, BigDecimal.ZERO); exp.put(m, BigDecimal.ZERO); added.put(m, 0); left.put(m, 0); });

        Map<Long, Student> studentById = new HashMap<>();
        List<Student> allStudents = students.findBySchoolId(sid);
        allStudents.forEach(s -> studentById.put(s.id, years.view(s, sel)));
        Map<Long, String> className = new HashMap<>();
        classes.findBySchoolId(sid).forEach(c -> className.put(c.id, c.name + " - " + c.section));
        Map<Long, String> staffType = new HashMap<>();
        staff.findBySchoolId(sid).forEach(s -> staffType.put(s.id, s.category));

        Map<String, BigDecimal> byClass = new LinkedHashMap<>(), byMode = new LinkedHashMap<>(),
                salaryByType = new LinkedHashMap<>(), expByCat = new LinkedHashMap<>();

        for (FeeReceipt r : receipts.findBySchoolId(sid)) {
            String m = ym(r.paidOn);
            if (!in.containsKey(m)) continue;
            add(in, m, r.paid);
            if (only != null && !only.equals(m)) continue;
            Student s = studentById.get(r.studentId);
            add(byClass, s == null ? "Other" : className.getOrDefault(s.classId, "No class"), r.paid);
            add(byMode, r.mode == null ? "Other" : r.mode, r.paid);
        }
        for (SalarySlip p : slips.findBySchoolId(sid)) {
            String m = ym(p.paidOn);
            if (!sal.containsKey(m)) continue;
            BigDecimal got = Calc.paidOrNet(p.paidAmount, p.netPay);   // what was really paid
            add(sal, m, got);
            if (only == null || only.equals(m)) add(salaryByType, staffType.getOrDefault(p.staffId, "Staff"), got);
        }
        for (Expense e : expenses.findBySchoolId(sid)) {
            if (!exp.containsKey(e.expenseMonth)) continue;
            add(exp, e.expenseMonth, e.amount);
            if (only == null || only.equals(e.expenseMonth)) add(expByCat, e.category, e.amount);
        }
        for (Student s : allStudents) {
            String a = ym(s.admissionDate), l = ym(s.leftOn);
            if (added.containsKey(a)) added.merge(a, 1, Integer::sum);
            if (left.containsKey(l)) left.merge(l, 1, Integer::sum);
        }

        List<Map<String, Object>> monthRows = new ArrayList<>();
        BigDecimal tin = BigDecimal.ZERO, tsal = BigDecimal.ZERO, texp = BigDecimal.ZERO;
        int tAdd = 0, tLeft = 0;
        for (String m : months) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("month", m);
            r.put("income", Calc.money(in.get(m)));
            r.put("salary", Calc.money(sal.get(m)));
            r.put("expense", Calc.money(exp.get(m)));
            r.put("profit", Calc.money(in.get(m).subtract(sal.get(m)).subtract(exp.get(m))));
            r.put("added", added.get(m));
            r.put("left", left.get(m));
            monthRows.add(r);
            if (only == null || only.equals(m)) {
                tin = tin.add(in.get(m)); tsal = tsal.add(sal.get(m)); texp = texp.add(exp.get(m));
                tAdd += added.get(m); tLeft += left.get(m);
            }
        }
        int active = years.list(allStudents.stream().filter(s -> s.active).toList(), sel, true).size();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("session", sel);
        out.put("month", only);
        out.put("income", Calc.money(tin));
        out.put("salary", Calc.money(tsal));
        out.put("expense", Calc.money(texp));
        out.put("profit", Calc.money(tin.subtract(tsal).subtract(texp)));
        out.put("studentsAdded", tAdd);
        out.put("studentsLeft", tLeft);
        out.put("activeStudents", active);
        out.put("months", monthRows);
        out.put("incomeByClass", rows(byClass));
        out.put("incomeByMode", rows(byMode));
        out.put("salaryByType", rows(salaryByType));
        out.put("expenseByCategory", rows(expByCat));
        return out;
    }
}
