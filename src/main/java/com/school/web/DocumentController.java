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
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    private final Tenant tenant;
    private final PdfService pdf;
    private final MailService mail;
    private final Repos.Users users;
    private final Repos.Students students;
    private final Repos.Classes classes;
    private final Repos.FeeReceipts receipts;
    private final Repos.StaffRepo staff;
    private final Repos.SalarySlips slips;
    private final Repos.Exams exams;
    private final Repos.Subjects subjects;
    private final ExamController examController;
    private final MoneyController money;
    private final SchoolController schoolController;
    private final Repos.Families families;

    public DocumentController(Tenant tenant, PdfService pdf, MailService mail, Repos.Users users, Repos.Students students,
                              Repos.Classes classes, Repos.FeeReceipts receipts, Repos.StaffRepo staff,
                              Repos.SalarySlips slips, Repos.Exams exams, Repos.Subjects subjects, ExamController examController,
                              MoneyController money, SchoolController schoolController, Repos.Families families) {
        this.families = families;
        this.tenant = tenant;
        this.pdf = pdf;
        this.mail = mail;
        this.users = users;
        this.students = students;
        this.classes = classes;
        this.receipts = receipts;
        this.staff = staff;
        this.slips = slips;
        this.exams = exams;
        this.subjects = subjects;
        this.examController = examController;
        this.money = money;
        this.schoolController = schoolController;
    }

    private record Doc(String title, String fileName, String email, String person, byte[] bytes) {}

    /**
     * One A4 sheet (or several pages) of small fee slips for many receipts at once.
     * GET /documents/fee-sheet?ids=1,2,3&perPage=2&copies=true
     * perPage = students per page, 1 to 4 (default 2). copies = also print a Student Copy next to each School Copy.
     */
    @GetMapping("/fee-sheet")
    public ResponseEntity<byte[]> feeSheet(@RequestParam List<Long> ids,
                                           @RequestParam(defaultValue = "2") int perPage,
                                           @RequestParam(defaultValue = "false") boolean copies) {
        if (ids.isEmpty()) throw ApiException.bad("Choose at least one receipt");
        if (ids.size() > 200) throw ApiException.bad("Print at most 200 receipts at a time");
        if (perPage < 1 || perPage > 4) throw ApiException.bad("Students per page must be 1 to 4");
        School school = tenant.school();
        List<PdfService.Slip> slips = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(ids)) {
            FeeReceipt r = receipts.findByIdAndSchoolId(id, school.id).orElseThrow(() -> ApiException.notFound("Receipt"));
            Student s = student(r.studentId, sessionOf(r));
            List<List<String>> rows = new ArrayList<>();
            if (r.fromMonth != null && r.tuitionAmount == null)
                rows.add(row(r.fromMonth.equals(r.toMonth) ? "Monthly fee " + r.fromMonth : "Monthly fee " + r.fromMonth + " to " + r.toMonth, r.monthsAmount));
            else if (r.fromMonth != null) {
                String when = r.fromMonth.equals(r.toMonth) ? r.fromMonth : r.fromMonth + " to " + r.toMonth;
                rows.add(row("Tuition " + when, r.tuitionAmount));
                if (r.transportAmount != null && r.transportAmount.signum() != 0) rows.add(row("Transport " + when, r.transportAmount));
                if (r.hostelAmount != null && r.hostelAmount.signum() != 0) rows.add(row("Hostel " + when, r.hostelAmount));
            }
            money.extras(r).forEach(e -> rows.add(row("Other: " + e.name(), e.amount())));
            if (r.discount != null && r.discount.signum() != 0) rows.add(row("Less: discount", r.discount));
            slips.add(new PdfService.Slip("R-" + school.id + "-" + r.id, String.valueOf(r.paidOn), r.mode, r.remark, "Session " + sessionOf(r) + (r.paymentReason == null ? "" : " | " + r.paymentReason), s.name, s.admissionNo,
                    className(s), s.rollNo == null ? null : String.valueOf(s.rollNo),
                    rows, String.valueOf(r.paid), String.valueOf(r.duesAfter), PdfService.rupeesInWords(r.paid)));
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"fee-slips.pdf\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(pdf.buildSlipSheet(school, slips, perPage, copies));
    }

    /**
     * Admit cards of a whole class for one exam, ready to print.
     * GET /documents/admit-cards?examId=5&perPage=2&studentIds=1,2,3
     * perPage = 1 (one big card per page) or 2 (two cards per page). studentIds is optional: leave it out for the whole class.
     */
    @GetMapping("/admit-cards")
    public ResponseEntity<byte[]> admitCards(@RequestParam Long examId,
                                             @RequestParam(defaultValue = "2") int perPage,
                                             @RequestParam(required = false) List<Long> studentIds) {
        School school = tenant.school();
        Exam e = exams.findByIdAndSchoolId(examId, school.id).orElseThrow(() -> ApiException.notFound("Exam"));
        List<Student> list = years.list(students.findBySchoolIdAndActiveTrue(school.id),
                        years.closed(school.id, e.session) ? e.session : null, true).stream()
                .filter(s -> e.classId.equals(s.classId))
                .filter(s -> studentIds == null || studentIds.isEmpty() || studentIds.contains(s.id))
                .sorted(Comparator.comparing((Student s) -> rollKey(s.rollNo)).thenComparing(s -> s.name == null ? "" : s.name.toLowerCase()))
                .toList();
        requireAdmitOpen(e);
        if (list.isEmpty()) throw ApiException.bad("There are no students in this class yet");
        if (list.size() > 300) throw ApiException.bad("Print at most 300 admit cards at a time");
        List<Subject> subs = subjects.findBySchoolIdAndClassId(school.id, e.classId);
        List<PdfService.AdmitCard> cards = new ArrayList<>();
        for (Student s : list) cards.add(admitCard(s, e, subs));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"admit-cards.pdf\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(pdf.buildAdmitCards(school, cards, perPage));
    }

    /** Roll numbers sort as numbers (2 before 10); students without one go last. */
    private static long rollKey(String roll) {
        try { return roll == null || roll.isBlank() ? Long.MAX_VALUE : Long.parseLong(roll.trim()); }
        catch (NumberFormatException ex) { return Long.MAX_VALUE - 1; }
    }

    private PdfService.AdmitCard admitCard(Student s, Exam e, List<Subject> subs) {
        Map<?, ?> d = (Map<?, ?>) schoolController.studentOne(s.id).get("details");
        Map<Long, java.time.LocalDate> dates = Calc.subjectDates(e.subjectDates);
        // papers in date order; subjects without a date go last
        List<List<String>> rows = subs.stream()
                .sorted(Comparator.comparing((Subject x) -> dates.getOrDefault(x.id, java.time.LocalDate.MAX))
                        .thenComparing(x -> x.name == null ? "" : x.name.toLowerCase()))
                .map(x -> dates.isEmpty() ? row(x.name, x.maxMarks)
                        : row(x.name, x.maxMarks, PdfService.paperDate(dates.get(x.id)))).toList();
        java.time.LocalDate end = Calc.examEnd(e.examDate, e.subjectDates);
        String when = PdfService.admitDate(e.examDate);
        if (e.examDate != null && end.isAfter(e.examDate)) when = PdfService.paperDate(e.examDate) + " to " + PdfService.paperDate(end);
        Object father = d.get("fatherName");
        return new PdfService.AdmitCard(e.name, e.type, e.session != null ? e.session : s.session, when,
                s.name, s.admissionNo, s.rollNo, className(s), s.dob == null ? null : String.valueOf(s.dob),
                father == null ? null : String.valueOf(father), s.photoUrl, rows);
    }

    private static java.time.LocalDate today() { return java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")); }

    private void requireAdmitOpen(Exam e) {
        if (!Calc.admitOpen(Calc.examEnd(e.examDate, e.subjectDates), today()))
            throw ApiException.bad("Admit cards of this exam are closed: more than " + Calc.ADMIT_MONTHS + " months have passed since it ended");
    }

    /** One student's admit card. Without an examId it is the running or next exam of the class, else the last finished one (within 2 months). */
    private Doc admit(School school, Student s, Long examId) {
        Exam e;
        if (examId != null) {
            e = exams.findByIdAndSchoolId(examId, school.id).orElseThrow(() -> ApiException.notFound("Exam"));
            if (years.closed(school.id, e.session)) s = years.view(s, e.session);
            if (!e.classId.equals(s.classId)) throw ApiException.bad("This exam belongs to a different class");
        } else {
            java.time.LocalDate today = today();
            Long cls = s.classId;
            List<Exam> open = exams.findBySchoolIdAndClassId(school.id, cls).stream()
                    .filter(x -> years.selected() == null ? !years.closed(school.id, x.session) : years.selected().equals(x.session))
                    .filter(x -> x.examDate != null && Calc.admitOpen(Calc.examEnd(x.examDate, x.subjectDates), today))
                    .toList();
            // the running or next exam; when there is none, the one that finished last
            e = open.stream().filter(x -> !Calc.examEnd(x.examDate, x.subjectDates).isBefore(today))
                    .min(Comparator.comparing((Exam x) -> x.examDate))
                    .or(() -> open.stream().max(Comparator.comparing((Exam x) -> Calc.examEnd(x.examDate, x.subjectDates))))
                    .orElseThrow(() -> ApiException.bad("No exam with an admit card for this class. Create an exam with a date first (Exams page)"));
        }
        requireAdmitOpen(e);
        List<Subject> subs = subjects.findBySchoolIdAndClassId(school.id, e.classId);
        Student who = s;
        return new Doc("Admit Card", "admit-card-" + who.id + ".pdf", who.email, who.name,
                pdf.buildAdmitCards(school, List.of(admitCard(who, e, subs)), 1));
    }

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
            case "marksheet" -> marksheet(school, examId == null ? student(id) : student(id, exams.findByIdAndSchoolId(examId, school.id)
                    .map(x -> years.closed(school.id, x.session) ? x.session : years.selected()).orElse(years.selected())), examId, type);
            case "admit" -> admit(school, student(id), examId);
            case "admission" -> admission(school, student(id));
            case "tc" -> tc(school, student(id));
            case "fee" -> fee(school, id);
            case "feegroup" -> feeGroup(school, id);
            case "salary" -> salary(school, id);
            default -> throw ApiException.notFound("Document type");
        };
    }

    private Student student(Long id) {
        return student(id, years.selected());
    }

    /** The student as they were in that session. */
    private Student student(Long id, String session) {
        return years.view(students.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Student")), session);
    }

    /** The session a receipt belongs to: its first month, else the day it was paid. */
    private static String sessionOf(FeeReceipt r) {
        return r.fromMonth != null ? com.school.service.YearService.of(java.time.YearMonth.parse(r.fromMonth))
                : com.school.service.YearService.of(r.paidOn);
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
                pdf.build(school, "Transfer Certificate", "Academic Session " + (s.session == null ? com.school.service.YearService.current() : s.session), out, List.of("Class Teacher", "Office Seal", "Principal")));
    }

    private static String monthsLabel(FeeReceipt r) {
        return r.fromMonth.equals(r.toMonth) ? r.fromMonth : r.fromMonth + " to " + r.toMonth;
    }

    /**
     * The charge lines of a receipt: tuition, transport, hostel (when it had any), then the other heads (exam fee ...), then the discount.
     * Receipts saved before the split existed have one "Monthly fee" line instead.
     */
    private List<List<String>> chargeRows(FeeReceipt r) {
        List<List<String>> rows = new ArrayList<>();
        if (r.fromMonth != null) {
            if (r.tuitionAmount == null) {
                rows.add(row("Monthly fee " + monthsLabel(r) + " (@ " + r.monthlyRate + ")", r.monthsAmount));
            } else {
                rows.add(row("Tuition fee " + monthsLabel(r), r.tuitionAmount));
                if (r.transportAmount != null && r.transportAmount.signum() != 0) rows.add(row("Transport fee " + monthsLabel(r), r.transportAmount));
                if (r.hostelAmount != null && r.hostelAmount.signum() != 0) rows.add(row("Hostel fee " + monthsLabel(r), r.hostelAmount));
            }
        }
        money.extras(r).forEach(x -> rows.add(row("Other: " + x.name(), x.amount())));
        if (r.discount != null && r.discount.signum() != 0) rows.add(row("Less: discount", r.discount));
        return rows;
    }

    private Doc fee(School school, Long id) {
        FeeReceipt r = receipts.findByIdAndSchoolId(id, school.id).orElseThrow(() -> ApiException.notFound("Receipt"));
        Student s = student(r.studentId, sessionOf(r));
        List<List<String>> rows = new ArrayList<>();
        rows.add(row("Particular", "Amount (Rs)"));
        rows.addAll(chargeRows(r));
        rows.add(row("AMOUNT PAID", r.paid));
        List<List<String>> headRows = new ArrayList<>();
        headRows.add(row("Receipt no", "R-" + school.id + "-" + r.id, "Date", r.paidOn));
        headRows.add(row("Payment mode", r.mode, "Payment reason", r.paymentReason));
        if (r.payGroup != null) headRows.add(row("Family payment", "Paid together with brothers / sisters", "", ""));
        if (r.remark != null && !r.remark.isBlank()) headRows.add(row("Remark", r.remark, "", ""));
        List<Section> out = List.of(
                Section.pairs(null, headRows),
                studentBox(s), Section.totalled("Fee details", rows),
                Section.pairs(null, List.of(row("Balance dues after this receipt (Rs)", r.duesAfter),
                        row("Amount in words", PdfService.rupeesInWords(r.paid)))));
        return new Doc("Fee Receipt", "fee-receipt-" + r.id + ".pdf", s.email, s.name,
                pdf.build(school, "Fee Receipt", "Academic Session " + sessionOf(r), out, List.of("Parent", "Cashier")));
    }

    /** One receipt for a whole family payment: every child's itemized charges, what each paid, and the combined total. */
    private Doc feeGroup(School school, Long anyReceiptId) {
        FeeReceipt anchor = receipts.findByIdAndSchoolId(anyReceiptId, school.id).orElseThrow(() -> ApiException.notFound("Receipt"));
        if (anchor.payGroup == null) throw ApiException.bad("This receipt was not part of a family payment");
        List<FeeReceipt> list = receipts.findBySchoolIdAndPayGroupOrderByIdAsc(school.id, anchor.payGroup);
        Student first = student(list.get(0).studentId, sessionOf(anchor));
        String familyName = first.familyId == null ? null : families.findByIdAndSchoolId(first.familyId, school.id).map(f -> f.name).orElse(null);
        List<Section> out = new ArrayList<>();
        List<List<String>> head = new ArrayList<>();
        head.add(row("Family receipt no", "FR-" + school.id + "-" + list.get(0).id, "Date", anchor.paidOn));
        head.add(row("Family", familyName, "Children", list.stream().map(x -> x.studentId).distinct().count()));
        head.add(row("Payment mode", anchor.mode, "Payment reason", anchor.paymentReason));
        if (anchor.remark != null && !anchor.remark.isBlank()) head.add(row("Remark", anchor.remark, "", ""));
        out.add(Section.pairs(null, head));

        java.math.BigDecimal total = java.math.BigDecimal.ZERO;
        Map<Long, FeeReceipt> lastOf = new LinkedHashMap<>();      // newest receipt of each child in this payment = the dues left
        List<List<String>> sum = new ArrayList<>();
        sum.add(row("Child", "Paid (Rs)"));
        Map<Long, java.math.BigDecimal> paidBy = new LinkedHashMap<>();
        for (FeeReceipt r : list) {
            Student s = student(r.studentId, sessionOf(r));
            List<List<String>> rows = new ArrayList<>();
            rows.add(row("Particular", "Amount (Rs)"));
            rows.addAll(chargeRows(r));
            rows.add(row("PAID FOR " + s.name.toUpperCase(), r.paid));
            // payment reason of this child, when it differs from the shared one
            String why = r.paymentReason != null && !r.paymentReason.equals(anchor.paymentReason) ? " - " + r.paymentReason : "";
            out.add(Section.totalled(s.name + " (Adm no " + s.admissionNo + ", " + className(s) + ")" + why, rows));
            total = total.add(r.paid);
            lastOf.put(s.id, r);
            paidBy.merge(s.id, r.paid, java.math.BigDecimal::add);
        }
        java.math.BigDecimal left = java.math.BigDecimal.ZERO;
        for (var e : paidBy.entrySet()) sum.add(row(student(e.getKey()).name, e.getValue()));
        sum.add(row("TOTAL RECEIVED", total));
        out.add(Section.totalled("Amount received", sum));
        List<List<String>> after = new ArrayList<>();
        for (var e : lastOf.entrySet()) {
            after.add(row("Dues left: " + student(e.getKey()).name, e.getValue().duesAfter));
            left = left.add(e.getValue().duesAfter);
        }
        after.add(row("Combined dues left (Rs)", left));
        after.add(row("Amount in words", PdfService.rupeesInWords(total)));
        out.add(Section.pairs(null, after));
        return new Doc("Family Fee Receipt", "family-fee-receipt-" + list.get(0).id + ".pdf", first.email, familyName != null ? familyName : first.name,
                pdf.build(school, "Family Fee Receipt", "Academic Session " + sessionOf(anchor), out, List.of("Parent", "Cashier")));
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
                pdf.build(school, "Salary Slip", "For the month of " + monthLabel(p.salaryMonth) + " | Session " + com.school.service.YearService.of(java.time.YearMonth.parse(p.salaryMonth)), out, List.of("Employee", "Accountant", "Principal")));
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
