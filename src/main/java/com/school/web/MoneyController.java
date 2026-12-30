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
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    private final Tenant tenant;
    private final Repos.Students students;
    private final Repos.FeeReceipts receipts;
    private final Repos.StaffRepo staff;
    private final Repos.SalarySlips slips;
    private final ObjectMapper json;
    private final ServiceBilling billing;

    public MoneyController(Tenant tenant, Repos.Students students, Repos.FeeReceipts receipts, Repos.StaffRepo staff,
                           Repos.SalarySlips slips, ObjectMapper json, ServiceBilling billing) {
        this.billing = billing;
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

    /** The fee settings that applied in that month: last year's months keep last year's fee after a promotion. */
    private Student at(Student s, YearMonth m) { return years.view(s, com.school.service.YearService.of(m)); }

    private BigDecimal charge(Student s, List<Calc.Period> periods, YearMonth m) {
        Student t = at(s, m);
        return Calc.studentMonthCharge(t.tuitionFee, t.discountPercent, t.freeStudent, periods, m, s.admissionDate, s.leftOn);
    }

    private static Set<YearMonth> covered(List<FeeReceipt> list) {
        Set<YearMonth> out = new TreeSet<>();
        list.stream().filter(r -> r.fromMonth != null)
                .forEach(r -> out.addAll(Calc.months(YearMonth.parse(r.fromMonth), YearMonth.parse(r.toMonth))));
        return out;
    }

    private static YearMonth parseMonth(String m) {
        try { return YearMonth.parse(m); }
        catch (java.time.format.DateTimeParseException | NullPointerException e) { throw ApiException.bad("Month must look like 2026-12"); }
    }

    /**
     * dues = opening dues + every receipt's charges - everything paid
     *        + months since admission (up to this month) that have no receipt yet x current monthly fee.
     * A month in which the student joined or left is charged only for the days the student was enrolled
     * (admission day and leaving day both count), e.g. joined on the 21st of a 30-day month = 10/30 of the fee.
     * Old receipts keep their own amounts, so changing a fee later does not rewrite history.
     */
    Map<String, Object> ledger(Student s) {
        return ledger(s, receipts.findByStudentIdOrderByIdDesc(s.id), billing.calcPeriods(s.id));
    }

    /** Receipts and transport/hostel periods of a whole school, loaded in 2 queries instead of 2 per student. */
    record Bulk(Map<Long, List<FeeReceipt>> receipts, Map<Long, List<Calc.Period>> periods) {
        List<FeeReceipt> receiptsOf(Long studentId) { return receipts.getOrDefault(studentId, List.of()); }
        List<Calc.Period> periodsOf(Long studentId) { return periods.getOrDefault(studentId, List.of()); }
    }

    Bulk bulk(Long schoolId) {
        Map<Long, List<FeeReceipt>> byStudent = new HashMap<>();
        receipts.findBySchoolId(schoolId).stream()
                .sorted(Comparator.comparing((FeeReceipt r) -> r.id).reversed())     // same order as findByStudentIdOrderByIdDesc
                .forEach(r -> byStudent.computeIfAbsent(r.studentId, k -> new ArrayList<>()).add(r));
        return new Bulk(byStudent, billing.calcPeriodsBySchool(schoolId));
    }

    Map<String, Object> ledger(Student s, Bulk b) { return ledger(s, b.receiptsOf(s.id), b.periodsOf(s.id)); }

    private Map<String, Object> ledger(Student s, List<FeeReceipt> list, List<Calc.Period> periods) {
        // an old session shows the account as it stood on 31 March of that session
        if (years.past(s.schoolId)) {
            var last = com.school.service.YearService.end(years.selected());
            list = list.stream().filter(r -> r.paidOn == null || !r.paidOn.isAfter(last)).toList();
        }
        Set<YearMonth> done = covered(list);
        YearMonth end = s.leftOn == null ? YearMonth.now() : YearMonth.from(s.leftOn);
        if (years.past(s.schoolId)) {
            YearMonth last = YearMonth.from(com.school.service.YearService.end(years.selected()));
            if (end.isAfter(last)) end = last;
        }
        BigDecimal rate = rate(s);
        List<String> pendingMonths = new ArrayList<>();
        List<Map<String, Object>> breakdown = new ArrayList<>();
        BigDecimal pendingAmount = BigDecimal.ZERO;
        BigDecimal pTuition = BigDecimal.ZERO, pTransport = BigDecimal.ZERO, pHostel = BigDecimal.ZERO;
        for (YearMonth ym : Calc.months(YearMonth.from(s.admissionDate), end)) {
            if (done.contains(ym)) continue;
            int active = Calc.activeDays(ym, s.admissionDate, s.leftOn);
            // tuition for the enrolled days + transport / hostel for the days each period was on
            Student t = at(s, ym);
            BigDecimal[] parts = Calc.monthParts(t.tuitionFee, t.discountPercent, t.freeStudent, periods, ym, s.admissionDate, s.leftOn);
            BigDecimal amount = Calc.money(parts[0].add(parts[1]).add(parts[2]));
            pendingMonths.add(ym.toString());
            pendingAmount = pendingAmount.add(amount);
            pTuition = pTuition.add(parts[0]); pTransport = pTransport.add(parts[1]); pHostel = pHostel.add(parts[2]);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("month", ym.toString());
            b.put("activeDays", active);
            b.put("daysInMonth", ym.lengthOfMonth());
            b.put("amount", amount);
            b.put("tuition", parts[0]);
            b.put("transport", parts[1]);
            b.put("hostel", parts[2]);
            breakdown.add(b);
        }
        BigDecimal dues = Calc.nz(s.openingDues).add(pendingAmount);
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
        m.put("monthlyFee", rate);
        m.put("transportFee", Calc.transportPart(s.transportFee, s.freeStudent));
        m.put("hostelFee", Calc.transportPart(s.hostelFee, s.freeStudent));
        m.put("transportPointId", s.transportPointId);
        m.put("totalPaid", Calc.money(paid));
        m.put("dues", Calc.money(dues));
        // the same dues split by what they are for. "other" is everything that is not a month still to be billed:
        // old dues from before this system, and what is left unpaid on earlier receipts (extra heads, part payments). Always adds up to dues.
        Map<String, Object> items = new LinkedHashMap<>();
        items.put("tuition", Calc.money(pTuition));
        items.put("transport", Calc.money(pTransport));
        items.put("hostel", Calc.money(pHostel));
        items.put("other", Calc.money(dues.subtract(pTuition).subtract(pTransport).subtract(pHostel)));
        m.put("itemized", items);
        m.put("pendingMonths", pendingAmount.signum() == 0 ? List.of() : pendingMonths);
        m.put("pendingBreakdown", pendingAmount.signum() == 0 ? List.of() : breakdown);
        return m;
    }

    @GetMapping("/students/{id}/fees")
    public Map<String, Object> studentFees(@PathVariable Long id) {
        Student s = years.view(student(id), years.selected());
        Map<String, Object> m = ledger(s);
        String sel = years.selected();
        m.put("receipts", receipts.findByStudentIdOrderByIdDesc(id).stream()
                .filter(r -> sel == null || (r.paidOn != null && sel.equals(com.school.service.YearService.of(r.paidOn)))).toList());
        // what the screen needs to work out part-month charges itself, instantly, when transport / hostel changes
        m.put("tuitionNet", Calc.monthlyFee(s.tuitionFee, null, null, s.discountPercent, s.freeStudent));
        m.put("freeStudent", s.freeStudent);
        m.put("services", billing.of(id).stream().map(p -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("id", p.id); x.put("kind", p.kind); x.put("pointId", p.pointId); x.put("fee", p.fee);
            x.put("start", p.startDate); x.put("end", p.endDate);
            return x;
        }).toList());
        return m;
    }

    /** One row per active student with a status, for the Student Fees screen. Paid = no dues, Partial = dues and something paid, Due = dues and nothing paid. */
    @GetMapping("/fees/overview")
    public Map<String, Object> overview() {
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal collected = BigDecimal.ZERO, pending = BigDecimal.ZERO;
        Bulk bulk = bulk(tenant.id());
        for (Student s : years.list(students.findBySchoolIdAndActiveTrue(tenant.id()), null, false)) {
            Map<String, Object> m = ledger(s, bulk);
            BigDecimal dues = (BigDecimal) m.get("dues"), paid = (BigDecimal) m.get("totalPaid");
            m.put("rollNo", s.rollNo);
            m.put("status", dues.signum() <= 0 ? "Paid" : paid.signum() > 0 ? "Partial" : "Due");
            collected = collected.add(paid);
            if (dues.signum() > 0) pending = pending.add(dues);
            rows.add(m);
        }
        return Map.of("rows", rows, "collected", Calc.money(collected), "pending", Calc.money(pending));
    }

    /** Students who were given a TC, with what they paid and still owe. */
    @GetMapping("/tc-students")
    public List<Map<String, Object>> tcStudents() {
        Bulk bulk = bulk(tenant.id());
        return students.findBySchoolIdAndTcIssuedTrue(tenant.id()).stream().map(saved -> {
            Student s = years.view(saved, years.selected());
            Map<String, Object> m = ledger(s, bulk);
            m.put("leftOn", s.leftOn);
            return m;
        }).toList();
    }

    @GetMapping("/fees/pending")
    public List<Map<String, Object>> pending(@RequestParam(required = false) Long classId) {
        Bulk bulk = bulk(tenant.id());
        return years.list(students.findBySchoolIdAndActiveTrue(tenant.id()), null, false).stream()
                .filter(s -> classId == null || classId.equals(s.classId))
                .map(s -> ledger(s, bulk))
                .filter(m -> ((BigDecimal) m.get("dues")).signum() > 0)
                .toList();
    }

    @PostMapping("/fees")
    public synchronized FeeReceipt collect(@Valid @RequestBody Dto.FeeIn in) {
        return createReceipt(student(in.studentId()), in, null);
    }

    /** Makes one receipt for one student. payGroup is shared by the receipts of one "pay for the family" payment (null for a normal one). */
    FeeReceipt createReceipt(Student s, Dto.FeeIn in, String payGroup) {
        FeeReceipt r = new FeeReceipt();
        r.payGroup = payGroup;
        r.schoolId = s.schoolId;
        r.studentId = s.id;
        r.monthlyRate = rate(in.fromMonth() == null || in.fromMonth().isBlank() ? s : at(s, YearMonth.parse(in.fromMonth())));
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
            // part months (admission or leaving month) are charged by days; the admin may override the total
            List<Calc.Period> periods = billing.calcPeriods(s.id);
            BigDecimal auto = months.stream().map(m -> charge(s, periods, m))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            r.monthsAutoAmount = Calc.money(auto);
            r.monthsAmount = in.monthsAmount() != null ? Calc.money(in.monthsAmount()) : r.monthsAutoAmount;
            setParts(r, s, periods);
        } else if (in.monthsAmount() != null) {
            throw ApiException.bad("Choose the months first, or leave the months amount empty");
        }
        if (r.monthsAutoAmount == null) r.monthsAutoAmount = BigDecimal.ZERO;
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
        r.paymentReason = in.paymentReason() == null || in.paymentReason().isBlank() ? null : in.paymentReason().trim();
        receipts.save(r);
        r.duesAfter = (BigDecimal) ledger(s).get("dues");
        return receipts.save(r);
    }

    /** Writes the tuition / transport / hostel split of the months amount of a receipt (they add up to monthsAmount). */
    private void setParts(FeeReceipt r, Student s, List<Calc.Period> periods) {
        BigDecimal[] auto = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        for (YearMonth m : Calc.months(YearMonth.parse(r.fromMonth), YearMonth.parse(r.toMonth))) {
            Student t = at(s, m);
            BigDecimal[] p = Calc.monthParts(t.tuitionFee, t.discountPercent, t.freeStudent, periods, m, s.admissionDate, s.leftOn);
            for (int i = 0; i < 3; i++) auto[i] = auto[i].add(p[i]);
        }
        BigDecimal[] split = Calc.splitAmount(r.monthsAmount, auto);
        r.tuitionAmount = split[0];
        r.transportAmount = split[1];
        r.hostelAmount = split[2];
    }

    /** Admin override: change the months amount, discount, paid amount or remark of a saved receipt. Dues are worked out again. */
    @PutMapping("/fees/{id}")
    public synchronized FeeReceipt editReceipt(@PathVariable Long id, @Valid @RequestBody Dto.FeeEdit in) {
        FeeReceipt r = receipts.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Receipt"));
        Student s = student(r.studentId);
        BigDecimal auto = BigDecimal.ZERO;
        List<Calc.Period> periods = billing.calcPeriods(s.id);
        if (r.fromMonth != null)
            auto = Calc.months(YearMonth.parse(r.fromMonth), YearMonth.parse(r.toMonth)).stream()
                    .map(m -> charge(s, periods, m))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        else if (in.monthsAmount() != null && in.monthsAmount().signum() > 0)
            throw ApiException.bad("This receipt has no months, so there is no months amount to change");
        r.monthsAutoAmount = Calc.money(auto);
        r.monthsAmount = r.fromMonth == null ? BigDecimal.ZERO : in.monthsAmount() != null ? Calc.money(in.monthsAmount()) : r.monthsAutoAmount;
        if (in.discount().compareTo(r.monthsAmount.add(r.extrasAmount)) > 0) throw ApiException.bad("Discount is more than the charges on this receipt");
        if (r.fromMonth != null) setParts(r, s, periods);
        r.discount = in.discount();
        r.paid = in.paid();
        if (in.remark() != null) r.remark = in.remark();
        if (in.paymentReason() != null) r.paymentReason = in.paymentReason().isBlank() ? null : in.paymentReason().trim();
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
        String sel = years.selected();
        return slips.findByStaffIdOrderBySalaryMonthDesc(member(id).id).stream()
                .filter(x -> sel == null || sel.equals(com.school.service.YearService.of(YearMonth.parse(x.salaryMonth)))).toList();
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
        // the automatic amount is always kept; an admin override is shown as such
        p.autoNetPay = p.netPay;
        p.netOverridden = in.netPayOverride() != null && Calc.money(in.netPayOverride()).compareTo(p.autoNetPay) != 0;
        if (in.netPayOverride() != null) p.netPay = Calc.money(in.netPayOverride());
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

    /** Admin override of a saved slip: net pay (empty = back to automatic), money paid, remark. Later months' dues are worked out again. */
    @PutMapping("/salaries/{id}")
    public synchronized SalarySlip editSlip(@PathVariable Long id, @Valid @RequestBody Dto.SalaryEdit in) {
        SalarySlip x = slips.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Salary slip"));
        if (in.netPay() != null) {
            x.netPay = Calc.money(in.netPay());
            x.netOverridden = x.autoNetPay == null || x.netPay.compareTo(x.autoNetPay) != 0;
        } else if (x.autoNetPay != null) {
            x.netPay = x.autoNetPay;
            x.netOverridden = false;
        }
        if (in.paidAmount() != null) x.paidAmount = Calc.money(in.paidAmount());
        if (in.remark() != null) x.remark = in.remark();
        slips.save(x);
        recalc(x.staffId);
        return slips.findById(x.id).orElse(x);
    }

    /**
     * Salary for the exact days worked in a month. The month's real length is used (30, 31, 28 or 29 days):
     * 10 days worked of a 30-day month on 30000 = 30000 x 10 / 30 = 10000. Days before joining and after the last working day are not paid.
     */
    @GetMapping("/staff/{id}/salary-preview")
    public Map<String, Object> salaryPreview(@PathVariable Long id, @RequestParam String month) {
        Staff s = member(id);
        YearMonth ym = parseMonth(month);
        int days = ym.lengthOfMonth(), active = Calc.activeDays(ym, s.joiningDate, s.leftOn);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("month", ym.toString());
        m.put("daysInMonth", days);
        m.put("activeDays", active);
        m.put("inactiveDays", days - active);
        m.put("monthlySalary", Calc.money(s.monthlySalary));
        m.put("autoBasic", Calc.proRata(s.monthlySalary, active, days));
        return m;
    }

    /**
     * Everything the system worked out for one month (this month by default), for the admin dashboard:
     * fees to collect (pro-rata for part months), transport, dues and the salary of every staff member.
     * Every row can be opened and overridden from the dashboard.
     */
    @GetMapping("/dashboard/totals")
    public Map<String, Object> totals(@RequestParam(required = false) String month) {
        YearMonth asked = month == null || month.isBlank() ? YearMonth.now() : parseMonth(month);
        String sel = years.selected();
        // the month shown always lies inside the chosen session
        YearMonth ym = sel == null || com.school.service.YearService.of(asked).equals(sel) ? asked
                : YearMonth.from(years.past(tenant.id()) ? com.school.service.YearService.end(sel) : com.school.service.YearService.start(sel));
        Long sid = tenant.id();
        int days = ym.lengthOfMonth();
        BigDecimal feesExpected = BigDecimal.ZERO, transportExpected = BigDecimal.ZERO, duesTotal = BigDecimal.ZERO;
        List<Map<String, Object>> studentRows = new ArrayList<>();
        Bulk bulk = bulk(sid);
        List<FeeReceipt> allReceipts = new ArrayList<>();
        bulk.receipts().values().forEach(allReceipts::addAll);
        for (Student s : years.list(students.findBySchoolIdAndActiveTrue(sid), null, false)) {
            int active = Calc.activeDays(ym, s.admissionDate, s.leftOn);
            Map<String, Object> led = ledger(s, bulk);
            BigDecimal dues = (BigDecimal) led.get("dues");
            if (active == 0 && dues.signum() <= 0) continue;          // not admitted yet in this month
            List<Calc.Period> periods = bulk.periodsOf(s.id);
            BigDecimal fee = charge(s, periods, ym);
            BigDecimal transport = Calc.servicesCharge(periods, ServiceBilling.TRANSPORT, ym, s.admissionDate, s.leftOn, s.freeStudent);
            feesExpected = feesExpected.add(fee);
            transportExpected = transportExpected.add(transport);
            if (dues.signum() > 0) duesTotal = duesTotal.add(dues);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("studentId", s.id);
            row.put("name", s.name);
            row.put("admissionNo", s.admissionNo);
            row.put("classId", s.classId);
            row.put("activeDays", active);
            row.put("daysInMonth", days);
            row.put("monthlyFee", led.get("monthlyFee"));
            row.put("monthFee", fee);
            row.put("transport", transport);
            row.put("transportPointId", s.transportPointId);
            row.put("dues", dues);
            studentRows.add(row);
        }
        BigDecimal collected = allReceipts.stream()
                .filter(r -> r.paidOn != null && YearMonth.from(r.paidOn).equals(ym)).map(r -> r.paid).reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal payrollAuto = BigDecimal.ZERO, payrollFinal = BigDecimal.ZERO, salaryPaid = BigDecimal.ZERO;
        List<Map<String, Object>> staffRows = new ArrayList<>();
        Map<Long, List<SalarySlip>> slipsOf = new HashMap<>();                 // all slips in one query, not one query per staff member
        slips.findBySchoolId(sid).stream()
                .sorted(Comparator.comparing((SalarySlip x) -> x.salaryMonth, Comparator.nullsLast(Comparator.<String>naturalOrder())).reversed())
                .forEach(x -> slipsOf.computeIfAbsent(x.staffId, k -> new ArrayList<>()).add(x));
        for (Staff st : staff.findBySchoolId(sid)) {
            if (!st.active) continue;
            int active = Calc.activeDays(ym, st.joiningDate, st.leftOn);
            if (active == 0) continue;
            BigDecimal auto = Calc.proRata(st.monthlySalary, active, days);
            SalarySlip slip = slipsOf.getOrDefault(st.id, List.of()).stream()
                    .filter(x -> ym.toString().equals(x.salaryMonth)).findFirst().orElse(null);
            BigDecimal shown = slip != null ? slip.netPay : auto;
            payrollAuto = payrollAuto.add(auto);
            payrollFinal = payrollFinal.add(shown);
            if (slip != null) salaryPaid = salaryPaid.add(Calc.paidOrNet(slip.paidAmount, slip.netPay));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("staffId", st.id);
            row.put("name", st.name);
            row.put("designation", st.designation);
            row.put("monthlySalary", Calc.money(st.monthlySalary));
            row.put("activeDays", active);
            row.put("daysInMonth", days);
            row.put("autoSalary", auto);
            row.put("slipId", slip == null ? null : slip.id);
            row.put("slipNetPay", slip == null ? null : slip.netPay);
            row.put("overridden", slip != null && slip.netOverridden);
            row.put("salary", shown);
            staffRows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", ym.toString());
        out.put("daysInMonth", days);
        out.put("feesExpected", Calc.money(feesExpected));
        out.put("transportExpected", Calc.money(transportExpected));
        out.put("feesCollected", Calc.money(collected));
        out.put("duesTotal", Calc.money(duesTotal));
        out.put("payrollAuto", Calc.money(payrollAuto));
        out.put("payrollFinal", Calc.money(payrollFinal));
        out.put("salaryPaid", Calc.money(salaryPaid));
        out.put("students", studentRows);
        out.put("staff", staffRows);
        return out;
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
