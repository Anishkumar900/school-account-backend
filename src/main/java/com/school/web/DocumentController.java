package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.*;
import com.school.service.PdfService.Section;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/**
 * Documents: marksheet, admission form, transfer certificate, fee receipt, salary slip.
 * GET  /documents/{kind}/{id}        -> PDF (download or print)
 * POST /documents/{kind}/{id}/email  -> email to the student / staff member, copy to the admin
 */
@RestController
@RequestMapping("/api/school/documents")
public class DocumentController {
    private final Tenant tenant;
    private final PdfService pdf;
    private final MailService mail;
    private final Repos.Users users;
    private final Repos.Students students;
    private final Repos.Classes classes;
    private final Repos.FeeReceipts receipts;
    private final Repos.StaffRepo staff;
    private final Repos.SalarySlips slips;
    private final ExamController examController;
    private final MoneyController money;
    private final SchoolController schoolController;

    public DocumentController(Tenant tenant, PdfService pdf, MailService mail, Repos.Users users, Repos.Students students,
                              Repos.Classes classes, Repos.FeeReceipts receipts, Repos.StaffRepo staff,
                              Repos.SalarySlips slips, ExamController examController, MoneyController money,
                              SchoolController schoolController) {
        this.tenant = tenant;
        this.pdf = pdf;
        this.mail = mail;
        this.users = users;
        this.students = students;
        this.classes = classes;
        this.receipts = receipts;
        this.staff = staff;
        this.slips = slips;
        this.examController = examController;
        this.money = money;
        this.schoolController = schoolController;
    }

    private record Doc(String title, String fileName, String email, String person, byte[] bytes) {}

    @GetMapping("/{kind}/{id}")
    public ResponseEntity<byte[]> download(@PathVariable String kind, @PathVariable Long id,
                                           @RequestParam(required = false) Long examId,
                                           @RequestParam(required = false) String type) {
        Doc d = make(kind, id, examId, type);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + d.fileName() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(d.bytes());
    }

    @PostMapping("/{kind}/{id}/email")
    public Map<String, Object> email(@PathVariable String kind, @PathVariable Long id,
                                     @RequestParam(required = false) Long examId,
                                     @RequestParam(required = false) String type) {
        Doc d = make(kind, id, examId, type);
        if (d.email() == null) throw ApiException.bad("No email address saved for " + d.person());
        School school = tenant.school();
        String admin = users.findBySchoolId(school.id).map(u -> u.email).orElse(null);
        String job = mail.sendAsync("Sent to " + d.email(), null, null, school, d.email(), admin, d.title() + " - " + school.name, d.title(),
                "<p>Dear " + MailService.esc(d.person()) + ",</p><p>Please find your <b>"
                        + MailService.esc(d.title()) + "</b> attached.</p><p>Regards,<br>" + MailService.esc(school.name) + "</p>",
                d.fileName(), d.bytes());
        return Map.of("message", "Sending to " + d.email() + "...", "jobId", job);
    }

    private Doc make(String kind, Long id, Long examId, String type) {
        School school = tenant.school();
        return switch (kind) {
            case "marksheet" -> marksheet(school, student(id), examId, type);
            case "admission" -> admission(school, student(id));
            case "tc" -> tc(school, student(id));
            case "fee" -> fee(school, id);
            case "salary" -> salary(school, id);
            default -> throw ApiException.notFound("Document type");
        };
    }

    private Student student(Long id) {
        return students.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Student"));
    }

    private String className(Student s) {
        return classes.findById(s.classId).map(c -> c.name + " - " + c.section).orElse("-");
    }

    private static List<String> row(Object... cells) {
        return Arrays.stream(cells).map(c -> c == null ? "-" : String.valueOf(c)).toList();
    }

    private Section studentBox(Student s) {
        Map<?, ?> d = (Map<?, ?>) schoolController.studentOne(s.id).get("details");
        return Section.pairs("Student details", List.of(
                row("Student name", s.name, "Admission no", s.admissionNo),
                row("Class", className(s), "Roll no", s.rollNo),
                row("Father's name", d.get("fatherName"), "Mother's name", d.get("motherName")),
                row("Date of birth", s.dob, "Session", s.session)));
    }

    private static String num(Object o) {
        if (o == null) return "-";
        try { return new java.math.BigDecimal(String.valueOf(o)).stripTrailingZeros().toPlainString(); }
        catch (NumberFormatException e) { return String.valueOf(o); }
    }

    private static java.math.BigDecimal bd(java.math.BigDecimal v) { return v == null ? java.math.BigDecimal.ZERO : v; }

    private Doc marksheet(School school, Student s, Long examId, String type) {
        List<ExamController.Result> results = examController.report(s.id, examId, type);
        if (results.isEmpty()) throw ApiException.bad("No marks entered for this selection");
        List<Section> out = new ArrayList<>();
        out.add(studentBox(s));
        for (ExamController.Result r : results) {
            List<List<String>> rows = new ArrayList<>();
            rows.add(row("Subject", "Max marks", "Marks obtained", "Status"));
            r.lines().forEach(l -> rows.add(row(l.subject(), l.max(), l.obtained(), l.passed() ? "Pass" : "Fail")));
            rows.add(row("TOTAL", r.max(), r.total(), r.percent() + "%   Grade " + r.grade()));
            out.add(Section.totalled(r.exam() + " (" + r.type() + ")", rows));
            out.add(Section.pairs(null, List.of(row("Percentage", r.percent() + "%", "Grade", r.grade(),
                    "Result", r.passed() ? "PASS" : "FAIL"))));
        }
        out.add(Section.text("Grading: A+ 90% and above, A 80%, B+ 70%, B 60%, C 50%, D 33%, below 33% F. "
                + "Failing any subject gives an overall F."));
        return new Doc("Marksheet", "marksheet-" + s.id + ".pdf", s.email, s.name,
                pdf.build(school, "Marksheet", s.session == null ? null : "Academic Session " + s.session, out,
                        List.of("Class Teacher", "Examination In-charge", "Principal")));
    }

    private static final Map<String, List<String>> ADMISSION_GROUPS = new LinkedHashMap<>();
    static {
        ADMISSION_GROUPS.put("Personal information", List.of("gender", "bloodGroup", "category", "religion", "aadhaarNo", "country", "height", "weight", "medicalHistory"));
        ADMISSION_GROUPS.put("Father's details", List.of("fatherName", "fatherQualification", "fatherOccupation", "fatherIncome", "fatherMobile", "fatherWhatsapp"));
        ADMISSION_GROUPS.put("Mother's details", List.of("motherName", "motherQualification", "motherOccupation", "motherIncome", "motherMobile", "motherWhatsapp"));
        ADMISSION_GROUPS.put("Present address", List.of("presentAddress", "presentLandmark", "presentCity", "presentDistrict", "presentState", "presentPincode"));
        ADMISSION_GROUPS.put("Permanent address", List.of("permanentAddress", "permanentLandmark", "permanentCity", "permanentDistrict", "permanentState", "permanentPincode"));
        ADMISSION_GROUPS.put("Previous school", List.of("previousSchool", "previousClass", "passingYear", "tcNo", "udiseCode"));
        ADMISSION_GROUPS.put("Other details", List.of("classCategory", "studentType", "rte", "minority", "pen", "apaarId", "transportRoute", "remark"));
    }

    private static final Map<String, String> LABELS = Map.of("pen", "PEN", "apaarId", "APAAR ID", "udiseCode", "UDISE code",
            "tcNo", "TC no", "aadhaarNo", "Aadhaar no", "rte", "RTE");

    private static String label(String key) {
        if (LABELS.containsKey(key)) return LABELS.get(key);
        String l = key.replaceAll("([A-Z])", " $1").toLowerCase();
        return Character.toUpperCase(l.charAt(0)) + l.substring(1);
    }

    private Doc admission(School school, Student s) {
        Map<?, ?> d = (Map<?, ?>) schoolController.studentOne(s.id).get("details");
        List<Section> out = new ArrayList<>();
        out.add(Section.pairs("Admission", List.of(
                row("Admission no", s.admissionNo, "Admission date", s.admissionDate),
                row("Class", className(s), "Session", s.session))));
        out.add(studentBox(s));
        for (Map.Entry<String, List<String>> g : ADMISSION_GROUPS.entrySet()) {
            List<String> cells = new ArrayList<>();
            for (String k : g.getValue()) {
                Object v = d.get(k);
                if (v == null || String.valueOf(v).isBlank()) continue;
                String value = String.valueOf(v);
                if (k.equals("aadhaarNo") && value.length() == 12) value = "XXXX XXXX " + value.substring(8);
                cells.add(label(k));
                cells.add(value);
            }
            if (cells.isEmpty()) continue;
            if (cells.size() % 4 != 0) { cells.add(""); cells.add(""); }
            List<List<String>> rows = new ArrayList<>();
            for (int i = 0; i < cells.size(); i += 4) rows.add(cells.subList(i, i + 4));
            out.add(Section.pairs(g.getKey(), rows));
        }
        out.add(Section.pairs("Fee structure", List.of(
                row("Monthly tuition (Rs)", num(s.tuitionFee), "Transport (Rs)", num(s.transportFee)),
                row("Hostel (Rs)", num(s.hostelFee), "Discount", num(s.discountPercent) + "%"))));
        out.add(Section.text("Declaration: I declare that the information given above is true and correct to the best of my "
                + "knowledge, and I agree to abide by the rules and regulations of the school."));
        return new Doc("Admission Form", "admission-" + s.id + ".pdf", s.email, s.name,
                pdf.build(school, "Admission Form", s.session == null ? null : "Session " + s.session, out,
                        List.of("Parent / Guardian", "Class Teacher", "Principal")));
    }

    private Doc tc(School school, Student s) {
        if (s.leftOn == null) throw ApiException.bad("Enter the leaving date and reason first");
        Map<?, ?> d = (Map<?, ?>) schoolController.studentOne(s.id).get("details");
        Object dues = money.studentFees(s.id).get("dues");
        List<Section> out = List.of(
                Section.pairs(null, List.of(row("TC no", "TC-" + school.id + "-" + s.id, "Admission no", s.admissionNo))),
                Section.pairs("Particulars", List.of(
                        row("1. Name of student", s.name),
                        row("2. Father's name", d.get("fatherName")),
                        row("3. Mother's name", d.get("motherName")),
                        row("4. Date of birth", s.dob),
                        row("5. Date of admission", s.admissionDate),
                        row("6. Class last studied", className(s)),
                        row("7. Date of leaving school", s.leftOn),
                        row("8. Reason for leaving", s.leaveReason),
                        row("9. Fee dues (Rs)", num(dues)),
                        row("10. General conduct", "Good"))),
                Section.text("This is to certify that " + s.name + ", son/daughter of " + (d.get("fatherName") == null ? "-" : d.get("fatherName"))
                        + ", was a bonafide student of this school from " + s.admissionDate + " to " + s.leftOn
                        + ". The above particulars are correct as per the school records."));
        return new Doc("Transfer Certificate", "tc-" + s.id + ".pdf", s.email, s.name,
                pdf.build(school, "Transfer Certificate", out, List.of("Class Teacher", "Office Seal", "Principal")));
    }

    private Doc fee(School school, Long id) {
        FeeReceipt r = receipts.findByIdAndSchoolId(id, school.id).orElseThrow(() -> ApiException.notFound("Receipt"));
        Student s = student(r.studentId);
        List<List<String>> rows = new ArrayList<>();
        rows.add(row("Particular", "Amount (Rs)"));
        if (r.fromMonth != null)
            rows.add(row("Monthly fee " + r.fromMonth + " to " + r.toMonth + " (@ " + r.monthlyRate + ")", r.monthsAmount));
        money.extras(r).forEach(x -> rows.add(row(x.name(), x.amount())));
        rows.add(row("Less: discount", r.discount));
        rows.add(row("AMOUNT PAID", r.paid));
        List<Section> out = List.of(
                Section.pairs(null, List.of(row("Receipt no", "R-" + school.id + "-" + r.id, "Date", r.paidOn),
                        row("Payment mode", r.mode, "Remark", r.remark))),
                studentBox(s), Section.totalled("Fee details", rows),
                Section.pairs(null, List.of(row("Balance dues after this receipt (Rs)", r.duesAfter),
                        row("Amount in words", PdfService.rupeesInWords(r.paid)))));
        return new Doc("Fee Receipt", "fee-receipt-" + r.id + ".pdf", s.email, s.name,
                pdf.build(school, "Fee Receipt", out, List.of("Parent", "Cashier")));
    }

    private Doc salary(School school, Long id) {
        SalarySlip p = slips.findByIdAndSchoolId(id, school.id).orElseThrow(() -> ApiException.notFound("Salary slip"));
        Staff s = staff.findByIdAndSchoolId(p.staffId, school.id).orElseThrow(() -> ApiException.notFound("Staff member"));
        List<List<String>> rows = new ArrayList<>();
        rows.add(row("Earnings", "Amount (Rs)", "Deductions", "Amount (Rs)"));
        boolean split = p.hra != null;   // slips saved before the breakdown existed only have totals
        if (split) {
            rows.add(row("Basic pay", p.basic, "Provident fund (PF)", p.pf));
            rows.add(row("House rent allowance (HRA)", p.hra, "Income tax", p.tax));
            rows.add(row("Dearness allowance (DA)", p.da, "Other deductions", p.otherDeduction));
            rows.add(row("Bonus", p.bonus, "Unpaid leave (" + p.absentDays + " of " + p.workingDays + " days)", p.absentCut));
        } else {
            rows.add(row("Basic pay", p.basic, "Deductions", p.deductions));
            rows.add(row("Allowances", p.allowances, "Unpaid leave (" + p.absentDays + " of " + p.workingDays + " days)", p.absentCut));
        }
        java.math.BigDecimal gross = bd(p.basic).add(bd(p.allowances));
        java.math.BigDecimal cuts = bd(p.deductions).add(bd(p.absentCut));
        rows.add(row("GROSS EARNINGS", gross, "TOTAL DEDUCTIONS", cuts));
        List<Section> out = List.of(
                Section.pairs("Employee details", List.of(
                        row("Name", s.name, "Designation", s.designation),
                        row("Category", s.category, "Joining date", s.joiningDate),
                        row("Salary month", monthLabel(p.salaryMonth), "Working days", p.workingDays),
                        row("Paid on", p.paidOn, "Mode", p.mode))),
                Section.totalled("Salary breakdown", rows),
                Section.pairs(null, salaryTotals(p)));
        return new Doc("Salary Slip " + monthLabel(p.salaryMonth), "salary-" + s.id + "-" + p.salaryMonth + ".pdf", s.email, s.name,
                pdf.build(school, "Salary Slip", "For the month of " + monthLabel(p.salaryMonth), out, List.of("Employee", "Accountant", "Principal")));
    }

    /** "2026-11" -> "November 2026" */
    private static String monthLabel(String ym) {
        try {
            return java.time.YearMonth.parse(ym).format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale.ENGLISH));
        } catch (Exception e) { return ym; }
    }

    /** Net pay, and when the slip was part paid or cleared an old due, the paid amount and the due that remains. */
    private static List<List<String>> salaryTotals(SalarySlip p) {
        java.math.BigDecimal paid = Calc.paidOrNet(p.paidAmount, p.netPay);
        boolean plain = (p.carriedDue == null || p.carriedDue.signum() == 0) && paid.compareTo(Calc.nz(p.netPay)) == 0;
        if (plain) return List.of(row("NET PAY (Rs)", p.netPay, "Amount in words", PdfService.rupeesInWords(p.netPay)));
        return List.of(
                row("NET PAY for the month (Rs)", p.netPay, "Due brought forward (Rs)", Calc.money(p.carriedDue)),
                row("AMOUNT PAID (Rs)", paid, "Due left after this slip (Rs)", Calc.money(p.dueAfter)),
                row("Amount in words", PdfService.rupeesInWords(paid), "", ""));
    }
}
