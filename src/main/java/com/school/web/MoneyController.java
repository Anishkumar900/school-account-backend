package com.school.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.*;

/** Student fees and staff salaries. */
@RestController
@RequestMapping("/api/school")
public class MoneyController {
    private final Tenant tenant;
    private final Repos.Students students;
    private final Repos.FeeReceipts receipts;
    private final Repos.StaffRepo staff;
    private final Repos.SalarySlips slips;
    private final ObjectMapper json;

    public MoneyController(Tenant tenant, Repos.Students students, Repos.FeeReceipts receipts, Repos.StaffRepo staff,
                           Repos.SalarySlips slips, ObjectMapper json) {
        this.tenant = tenant;
        this.students = students;
        this.receipts = receipts;
        this.staff = staff;
        this.slips = slips;
        this.json = json;
    }

    private Student student(Long id) {
        return students.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Student"));
    }

    private static BigDecimal rate(Student s) {
        return Calc.monthlyFee(s.tuitionFee, s.transportFee, s.hostelFee, s.discountPercent, s.freeStudent);
    }

    private static Set<YearMonth> covered(List<FeeReceipt> list) {
        Set<YearMonth> out = new TreeSet<>();
        list.stream().filter(r -> r.fromMonth != null)
                .forEach(r -> out.addAll(Calc.months(YearMonth.parse(r.fromMonth), YearMonth.parse(r.toMonth))));
        return out;
    }

    /**
     * dues = opening dues + every receipt's charges - everything paid
     *        + months since admission (up to this month) that have no receipt yet x current monthly fee.
     * Old receipts keep their own amounts, so changing a fee later does not rewrite history.
     */
    Map<String, Object> ledger(Student s) {
        List<FeeReceipt> list = receipts.findByStudentIdOrderByIdDesc(s.id);
        Set<YearMonth> done = covered(list);
        YearMonth end = s.leftOn == null ? YearMonth.now() : YearMonth.from(s.leftOn);
        List<String> pendingMonths = Calc.months(YearMonth.from(s.admissionDate), end).stream()
                .filter(m -> !done.contains(m)).map(YearMonth::toString).toList();
        BigDecimal dues = Calc.nz(s.openingDues).add(rate(s).multiply(BigDecimal.valueOf(pendingMonths.size())));
        BigDecimal paid = BigDecimal.ZERO;
        for (FeeReceipt r : list) {
            dues = dues.add(r.monthsAmount).add(r.extrasAmount).subtract(r.discount).subtract(r.paid);
            paid = paid.add(r.paid);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("studentId", s.id);
        m.put("name", s.name);
        m.put("admissionNo", s.admissionNo);
        m.put("classId", s.classId);
        m.put("monthlyFee", rate(s));
        m.put("totalPaid", Calc.money(paid));
        m.put("dues", Calc.money(dues));
        m.put("pendingMonths", rate(s).signum() == 0 ? List.of() : pendingMonths);
        return m;
    }

    @GetMapping("/students/{id}/fees")
    public Map<String, Object> studentFees(@PathVariable Long id) {
        Student s = student(id);
        Map<String, Object> m = ledger(s);
        m.put("receipts", receipts.findByStudentIdOrderByIdDesc(id));
        return m;
    }

    /** One row per active student with a status, for the Student Fees screen. Paid = no dues, Partial = dues and something paid, Due = dues and nothing paid. */
    @GetMapping("/fees/overview")
    public Map<String, Object> overview() {
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal collected = BigDecimal.ZERO, pending = BigDecimal.ZERO;
        for (Student s : students.findBySchoolIdAndActiveTrue(tenant.id())) {
            Map<String, Object> m = ledger(s);
            BigDecimal dues = (BigDecimal) m.get("dues"), paid = (BigDecimal) m.get("totalPaid");
            m.put("rollNo", s.rollNo);
            m.put("status", dues.signum() <= 0 ? "Paid" : paid.signum() > 0 ? "Partial" : "Due");
            collected = collected.add(paid);
            if (dues.signum() > 0) pending = pending.add(dues);
            rows.add(m);
        }
        return Map.of("rows", rows, "collected", Calc.money(collected), "pending", Calc.money(pending));
    }

    @GetMapping("/fees/pending")
    public List<Map<String, Object>> pending(@RequestParam(required = false) Long classId) {
        return students.findBySchoolIdAndActiveTrue(tenant.id()).stream()
                .filter(s -> classId == null || classId.equals(s.classId))
                .map(this::ledger)
                .filter(m -> ((BigDecimal) m.get("dues")).signum() > 0)
                .toList();
    }

    @PostMapping("/fees")
    public synchronized FeeReceipt collect(@Valid @RequestBody Dto.FeeIn in) {
        Student s = student(in.studentId());
        FeeReceipt r = new FeeReceipt();
        r.schoolId = s.schoolId;
        r.studentId = s.id;
        r.monthlyRate = rate(s);
        r.monthsAmount = BigDecimal.ZERO;
        boolean hasFrom = in.fromMonth() != null && !in.fromMonth().isBlank();
        boolean hasTo = in.toMonth() != null && !in.toMonth().isBlank();
        if (hasFrom != hasTo) throw ApiException.bad("Choose both From month and To month, or neither");
        if (hasFrom) {
            YearMonth from = YearMonth.parse(in.fromMonth()), to = YearMonth.parse(in.toMonth());
            if (to.isBefore(from)) throw ApiException.bad("To month is before From month");
            if (from.isBefore(YearMonth.from(s.admissionDate))) throw ApiException.bad("From month is before admission");
            List<YearMonth> months = Calc.months(from, to);
            if (months.size() > 24) throw ApiException.bad("At most 24 months in one receipt");
            Set<YearMonth> done = covered(receipts.findByStudentIdOrderByIdDesc(s.id));
            months.stream().filter(done::contains).findFirst().ifPresent(m -> {
                throw ApiException.conflict(m + " already has a receipt. Take only the dues payment for it");
            });
            r.fromMonth = from.toString();
            r.toMonth = to.toString();
            r.monthsAmount = r.monthlyRate.multiply(BigDecimal.valueOf(months.size()));
        }
        List<Dto.Extra> extras = in.extras() == null ? List.of() : in.extras();
        r.extrasAmount = extras.stream().map(Dto.Extra::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        try { r.extrasJson = json.writeValueAsString(extras); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
        r.discount = Calc.nz(in.discount());
        if (r.discount.compareTo(r.monthsAmount.add(r.extrasAmount)) > 0)
            throw ApiException.bad("Discount is more than the charges on this receipt");
        r.paid = in.paid();
        if (r.paid.signum() == 0 && !hasFrom && extras.isEmpty()) throw ApiException.bad("Enter an amount, months or a fee head");
        r.mode = in.mode();
        r.paidOn = in.paidOn();
        r.remark = in.remark();
        receipts.save(r);
        r.duesAfter = (BigDecimal) ledger(s).get("dues");
        return receipts.save(r);
    }

    /** To correct a mistake: delete the receipt and create it again. */
    @DeleteMapping("/fees/{id}")
    public Map<String, String> deleteReceipt(@PathVariable Long id) {
        receipts.delete(receipts.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Receipt")));
        return Map.of("message", "Receipt deleted");
    }

    List<Dto.Extra> extras(FeeReceipt r) {
        try { return json.readValue(r.extrasJson, new TypeReference<List<Dto.Extra>>() {}); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    // ---- salary ----

    private Staff member(Long id) {
        return staff.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Staff member"));
    }

    @GetMapping("/staff/{id}/salaries")
    public List<SalarySlip> salaryList(@PathVariable Long id) {
        return slips.findByStaffIdOrderBySalaryMonthDesc(member(id).id);
    }

    /** Due brought into a month: everything not paid in the months before it. */
    private BigDecimal dueBefore(Long staffId, String month) {
        BigDecimal run = BigDecimal.ZERO;
        List<SalarySlip> oldestFirst = new ArrayList<>(slips.findByStaffIdOrderBySalaryMonthDesc(staffId));
        Collections.reverse(oldestFirst);
        for (SalarySlip x : oldestFirst) {
            if (x.salaryMonth.compareTo(month) >= 0) break;
            run = Calc.dueAfter(run, x.netPay, Calc.paidOrNet(x.paidAmount, x.netPay));
        }
        return run;
    }

    /** Re-works carriedDue and dueAfter of every slip of this staff member, oldest month first. Runs after every save and delete. */
    private void recalc(Long staffId) {
        BigDecimal run = BigDecimal.ZERO;
        List<SalarySlip> all = new ArrayList<>(slips.findByStaffIdOrderBySalaryMonthDesc(staffId));
        Collections.reverse(all);
        for (SalarySlip x : all) {
            x.carriedDue = run;
            x.dueAfter = Calc.dueAfter(run, x.netPay, Calc.paidOrNet(x.paidAmount, x.netPay));
            run = x.dueAfter;
        }
        slips.saveAll(all);
    }

    @PostMapping("/staff/{id}/salaries")
    public synchronized SalarySlip pay(@PathVariable Long id, @Valid @RequestBody Dto.SalaryIn in) {
        Staff s = member(id);
        if (slips.existsByStaffIdAndSalaryMonth(id, in.salaryMonth()))
            throw ApiException.conflict("Salary for " + in.salaryMonth() + " is already entered");
        if (YearMonth.parse(in.salaryMonth()).isBefore(YearMonth.from(s.joiningDate)))
            throw ApiException.bad("Month is before the joining date");
        if (in.absentDays() > in.workingDays()) throw ApiException.bad("Absent days are more than working days");
        SalarySlip p = new SalarySlip();
        p.schoolId = s.schoolId;
        p.staffId = id;
        p.salaryMonth = in.salaryMonth();
        p.basic = in.basic();
        p.hra = Calc.nz(in.hra());
        p.da = Calc.nz(in.da());
        p.bonus = Calc.nz(in.bonus());
        p.pf = Calc.nz(in.pf());
        p.tax = Calc.nz(in.tax());
        p.otherDeduction = Calc.nz(in.otherDeduction());
        boolean split = p.hra.add(p.da).add(p.bonus).add(p.pf).add(p.tax).add(p.otherDeduction).signum() > 0;
        // new form sends the breakdown; the totals are always worked out here, never trusted from the browser
        p.allowances = split ? p.hra.add(p.da).add(p.bonus) : Calc.nz(in.allowances());
        p.deductions = split ? p.pf.add(p.tax).add(p.otherDeduction) : Calc.nz(in.deductions());
        p.workingDays = in.workingDays();
        p.absentDays = in.absentDays();
        p.absentCut = Calc.absentCut(p.basic, p.workingDays, p.absentDays);
        p.netPay = Calc.netSalary(p.basic, p.allowances, p.deductions, p.workingDays, p.absentDays);
        if (p.netPay.signum() < 0) throw ApiException.bad("Deductions are more than the salary");
        // salary 20000 but only 10000 paid -> 10000 stays as due and is added to the next month automatically
        BigDecimal carried = dueBefore(id, p.salaryMonth);
        p.paidAmount = Calc.money(in.paidAmount() != null ? in.paidAmount() : carried.add(p.netPay));
        p.carriedDue = carried;
        p.dueAfter = Calc.dueAfter(carried, p.netPay, p.paidAmount);
        p.mode = in.mode();
        p.paidOn = in.paidOn();
        p.remark = in.remark();
        slips.save(p);
        recalc(id);   // a slip added for an older month changes the due of the months after it
        return slips.findById(p.id).orElse(p);
    }

    /** What the school still owes this staff member (negative = paid in advance). */
    @GetMapping("/staff/{id}/salary-due")
    public Map<String, Object> salaryDue(@PathVariable Long id) {
        member(id);
        return Map.of("due", Calc.money(dueBefore(id, "9999-99")));
    }

    @DeleteMapping("/salaries/{id}")
    public Map<String, String> deleteSlip(@PathVariable Long id) {
        SalarySlip x = slips.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Salary slip"));
        slips.delete(x);                 // really removed from the database
        recalc(x.staffId);               // the due of the later months is worked out again
        return Map.of("message", "Salary entry deleted");
    }
}
