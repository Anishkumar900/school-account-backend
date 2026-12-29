package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.ApiException;
import com.school.service.Calc;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.format.TextStyle;
import java.util.*;

/**
 * The "Money Book": every rupee that came in (student fees) or went out (staff salary, extra expenses) in one list,
 * plus what is still to be received (student dues) and still to be paid (staff salary not entered yet).
 */
@RestController
@RequestMapping("/api/school/accounts")
public class AccountsController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    /** One line of the money book. direction is IN or OUT. group = class, staff type or expense type. */
    public record Txn(String date, String direction, String source, String group, String who, String detail,
                      String mode, BigDecimal amount) {}

    private static final int MAX_ROWS = 10000;

    private final Tenant tenant;
    private final MoneyController money;
    private final Repos.FeeReceipts receipts;
    private final Repos.SalarySlips slips;
    private final Repos.Expenses expenses;
    private final Repos.Students students;
    private final Repos.StaffRepo staff;
    private final Repos.Classes classes;

    public AccountsController(Tenant tenant, MoneyController money, Repos.FeeReceipts receipts, Repos.SalarySlips slips,
                              Repos.Expenses expenses, Repos.Students students, Repos.StaffRepo staff, Repos.Classes classes) {
        this.tenant = tenant;
        this.money = money;
        this.receipts = receipts;
        this.slips = slips;
        this.expenses = expenses;
        this.students = students;
        this.staff = staff;
        this.classes = classes;
    }

    private static String label(String ym) {
        YearMonth m = YearMonth.parse(ym);
        return m.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + m.getYear();
    }

    private static boolean within(LocalDate d, LocalDate a, LocalDate b) {
        return d != null && !d.isBefore(a) && !d.isAfter(b);
    }

    private String feeDetail(FeeReceipt r) {
        List<String> parts = new ArrayList<>();
        if (r.fromMonth != null) {
            parts.add("Fees " + label(r.fromMonth) + (r.toMonth != null && !r.toMonth.equals(r.fromMonth) ? " to " + label(r.toMonth) : ""));
        }
        try { for (Dto.Extra x : money.extras(r)) parts.add(x.name()); }
        catch (RuntimeException ex) { /* old receipt without fee heads */ }
        if (parts.isEmpty()) parts.add("Dues payment");
        return String.join(", ", parts);
    }

    /** Every payment received and made between two dates (inclusive), newest first. Filtering and totals are done in the browser. */
    @GetMapping("/transactions")
    public Map<String, Object> transactions(@RequestParam String from, @RequestParam String to) {
        LocalDate a, b;
        try { a = LocalDate.parse(from); b = LocalDate.parse(to); }
        catch (DateTimeParseException e) { throw ApiException.bad("Use dates like 2026-12-31"); }
        if (b.isBefore(a)) throw ApiException.bad("The To date is before the From date");
        Long sid = tenant.id();

        Map<Long, Student> studentById = new HashMap<>();
        students.findBySchoolId(sid).forEach(s -> studentById.put(s.id, years.view(s, years.selected())));
        Map<Long, String> className = new HashMap<>();
        classes.findBySchoolId(sid).forEach(c -> className.put(c.id, c.name + " - " + c.section));
        Map<Long, Staff> staffById = new HashMap<>();
        staff.findBySchoolId(sid).forEach(s -> staffById.put(s.id, s));

        List<Txn> rows = new ArrayList<>();
        for (FeeReceipt r : receipts.findBySchoolId(sid)) {
            if (Calc.nz(r.paid).signum() <= 0 || !within(r.paidOn, a, b)) continue;
            Student s = studentById.get(r.studentId);
            rows.add(new Txn(r.paidOn.toString(), "IN", "Student fees",
                    s == null ? "Other" : className.getOrDefault(s.classId, "No class"),
                    s == null ? "Student (removed)" : s.name, feeDetail(r), r.mode, Calc.money(r.paid)));
        }
        for (SalarySlip p : slips.findBySchoolId(sid)) {
            // the money really paid, not the salary that was due (a part payment shows its own amount)
            BigDecimal got = Calc.paidOrNet(p.paidAmount, p.netPay);
            if (got.signum() <= 0 || !within(p.paidOn, a, b)) continue;
            Staff s = staffById.get(p.staffId);
            boolean part = p.dueAfter != null && p.dueAfter.signum() > 0;
            rows.add(new Txn(p.paidOn.toString(), "OUT", "Staff salary", s == null ? "Staff" : s.category,
                    s == null ? "Staff (removed)" : s.name,
                    "Salary for " + label(p.salaryMonth) + (part ? " (part paid, Rs " + p.dueAfter + " due)" : ""), p.mode, Calc.money(got)));
        }
        for (Expense e : expenses.findBySchoolId(sid)) {
            if (!within(e.expenseDate, a, b)) continue;
            rows.add(new Txn(e.expenseDate.toString(), "OUT", "Extra expenses", e.category,
                    e.vendor != null ? e.vendor : e.title,
                    e.title + (e.billNo != null ? " (Bill " + e.billNo + ")" : ""), e.mode, Calc.money(e.amount)));
        }
        rows.sort(Comparator.comparing(Txn::date).reversed());
        boolean cut = rows.size() > MAX_ROWS;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", cut ? rows.subList(0, MAX_ROWS) : rows);
        out.put("truncated", cut);
        return out;
    }

    /**
     * Money still to receive (students with dues, as of today) and money still to pay
     * (active staff with no salary entered for a month of the session, up to this month).
     * The salary shown is the basic monthly salary; the final slip may change with leave and deductions.
     */
    @GetMapping("/dues")
    public Map<String, Object> dues(@RequestParam(required = false) String session) {
        Long sid = tenant.id();
        LocalDate now = LocalDate.now();
        YearMonth cur = YearMonth.from(now);
        String sel = session == null || session.isBlank() ? ExpenseController.sessionOf(now) : session;
        if (!sel.matches("^\\d{4}-\\d{4}$")) throw ApiException.bad("Session must look like 2026-2027");

        Map<Long, String> className = new HashMap<>();
        classes.findBySchoolId(sid).forEach(c -> className.put(c.id, c.name + " - " + c.section));

        // students who owe fees
        List<Map<String, Object>> owing = new ArrayList<>();
        BigDecimal owed = BigDecimal.ZERO;
        MoneyController.Bulk bulk = money.bulk(sid);
        for (Student s : years.list(students.findBySchoolIdAndActiveTrue(sid), null, false)) {
            Map<String, Object> l = money.ledger(s, bulk);
            BigDecimal d = (BigDecimal) l.get("dues");
            if (d.signum() <= 0) continue;
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("studentId", s.id);
            r.put("name", s.name);
            r.put("admissionNo", s.admissionNo);
            r.put("className", className.getOrDefault(s.classId, "-"));
            r.put("dues", d);
            r.put("totalPaid", l.get("totalPaid"));
            r.put("pendingMonths", l.get("pendingMonths"));
            owing.add(r);
            owed = owed.add(d);
        }
        owing.sort((x, y) -> ((BigDecimal) y.get("dues")).compareTo((BigDecimal) x.get("dues")));

        // staff whose salary is not entered yet
        YearMonth start = YearMonth.of(Integer.parseInt(sel.substring(0, 4)), 4);
        YearMonth end = start.plusMonths(11).isAfter(cur) ? cur : start.plusMonths(11);
        Set<String> paid = new HashSet<>();
        slips.findBySchoolId(sid).forEach(p -> paid.add(p.staffId + "|" + p.salaryMonth));
        List<Map<String, Object>> toPay = new ArrayList<>();
        BigDecimal payTotal = BigDecimal.ZERO;
        for (Staff s : staff.findBySchoolId(sid)) {
            if (!s.active || s.joiningDate == null) continue;
            YearMonth first = YearMonth.from(s.joiningDate).isAfter(start) ? YearMonth.from(s.joiningDate) : start;
            for (YearMonth m = first; !m.isAfter(end); m = m.plusMonths(1)) {
                if (paid.contains(s.id + "|" + m)) continue;
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("staffId", s.id);
                r.put("name", s.name);
                r.put("designation", s.designation);
                r.put("category", s.category);
                r.put("month", m.toString());
                r.put("amount", Calc.money(s.monthlySalary));
                r.put("status", m.equals(cur) ? "This month" : "Overdue");
                toPay.add(r);
                payTotal = payTotal.add(Calc.money(s.monthlySalary));
            }
        }
        // salary that was entered but only partly paid: the unpaid part is still to pay
        Map<Long, BigDecimal> unpaid = new HashMap<>();
        Map<Long, String> lastMonth = new HashMap<>();
        for (SalarySlip p : slips.findBySchoolId(sid)) {
            unpaid.merge(p.staffId, Calc.nz(p.netPay).subtract(Calc.paidOrNet(p.paidAmount, p.netPay)), BigDecimal::add);
            lastMonth.merge(p.staffId, p.salaryMonth, (x, y) -> x.compareTo(y) >= 0 ? x : y);
        }
        for (Staff s : staff.findBySchoolId(sid)) {
            BigDecimal d = unpaid.getOrDefault(s.id, BigDecimal.ZERO);
            if (!s.active || d.signum() <= 0) continue;
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("staffId", s.id);
            r.put("name", s.name);
            r.put("designation", s.designation);
            r.put("category", s.category);
            r.put("month", lastMonth.get(s.id));
            r.put("amount", Calc.money(d));
            r.put("status", "Part unpaid");
            toPay.add(r);
            payTotal = payTotal.add(Calc.money(d));
        }
        toPay.sort(Comparator.<Map<String, Object>, String>comparing(r -> (String) r.get("month"))
                .thenComparing(r -> (String) r.get("name")));

        Map<String, Object> receive = new LinkedHashMap<>();
        receive.put("total", Calc.money(owed));
        receive.put("count", owing.size());
        receive.put("rows", owing);
        Map<String, Object> pay = new LinkedHashMap<>();
        pay.put("total", Calc.money(payTotal));
        pay.put("count", toPay.size());
        pay.put("session", sel);
        pay.put("rows", toPay);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("toReceive", receive);
        out.put("toPay", pay);
        return out;
    }
}
