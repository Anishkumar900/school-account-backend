package com.school.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.*;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Transfer Certificate details.
 * GET /students/{id}/tc -> saved values, or values filled in from the school records when not saved yet
 * PUT /students/{id}/tc -> save (can be edited again any time). The PDF is at /documents/tc/{id}.
 */
@RestController
@RequestMapping("/api/school/students/{id}/tc")
public class TcController {
    /** Every editable value, with the name shown in error messages. */
    private static final Map<String, String> FIELDS = new LinkedHashMap<>();
    static {
        String[][] all = {
                {"admissionNo", "Admission No"}, {"tcNo", "Transfer Certificate No"}, {"date", "Date"},
                {"studentName", "Name of the Student"}, {"fatherName", "Father's Name"}, {"motherName", "Mother's Name"},
                {"dob", "Date of Birth"}, {"nationality", "Nationality"}, {"category", "Category"},
                {"admissionDate", "Date of Admission"}, {"lastClass", "Class last studied"}, {"lastExam", "Last Examination Passed"},
                {"qualified", "Qualified for promotion"}, {"promotedTo", "Class promoted to"}, {"subjects", "Subjects Studied"},
                {"workingDays", "Total Working Days"}, {"attendance", "Total Attendance"}, {"duesPaid", "All dues paid"},
                {"conduct", "Conduct and Character"}, {"reason", "Reason for Leaving"}, {"issueDate", "Date of Issue"},
                {"remarks", "Any Other Remarks"}, {"leftOn", "Date of leaving"}};
        for (String[] f : all) FIELDS.put(f[0], f[1]);
    }
    private static final Set<String> OPTIONAL = Set.of("category", "promotedTo", "remarks");
    private static final Set<String> DATES = Set.of("date", "dob", "admissionDate", "issueDate", "leftOn");
    private static final int MAX_LENGTH = 250;

    private final Tenant tenant;
    private final YearService years;
    private final CryptoService crypto;
    private final ObjectMapper json;
    private final Repos.Students students;
    private final Repos.Classes classes;
    private final Repos.Subjects subjects;
    private final Repos.TcRecords records;
    private final SchoolController schoolController;
    private final MoneyController money;

    public TcController(Tenant tenant, YearService years, CryptoService crypto, ObjectMapper json, Repos.Students students,
                        Repos.Classes classes, Repos.Subjects subjects, Repos.TcRecords records,
                        SchoolController schoolController, MoneyController money) {
        this.tenant = tenant;
        this.years = years;
        this.crypto = crypto;
        this.json = json;
        this.students = students;
        this.classes = classes;
        this.subjects = subjects;
        this.records = records;
        this.schoolController = schoolController;
        this.money = money;
    }

    public record View(boolean saved, Map<String, String> values) {}

    @GetMapping
    public View get(@PathVariable Long id) {
        Student s = years.view(student(id), years.selected());
        Optional<TcRecord> r = records.findByStudentId(id);
        Map<String, String> values = r.map(this::read).orElseGet(() -> defaults(s));
        // the leaving date belongs to the student record (it stops fee billing), so it is always read from there
        values.put("leftOn", text(s.leftOn));
        return new View(r.isPresent(), values);
    }

    @PutMapping
    @org.springframework.transaction.annotation.Transactional
    public View save(@PathVariable Long id, @RequestBody Map<String, String> in) {
        Student s = student(id);
        Map<String, String> values = new LinkedHashMap<>();
        for (String k : FIELDS.keySet()) {
            String v = in.get(k) == null ? "" : in.get(k).trim();
            if (v.length() > MAX_LENGTH) throw ApiException.bad(FIELDS.get(k) + ": use at most " + MAX_LENGTH + " characters");
            if (!v.isEmpty() && DATES.contains(k)) {
                try { LocalDate.parse(v); }
                catch (java.time.format.DateTimeParseException e) { throw ApiException.bad(FIELDS.get(k) + " is not a valid date"); }
            }
            values.put(k, v);
        }
        if (!values.get("leftOn").isEmpty()) {
            LocalDate left = LocalDate.parse(values.get("leftOn"));
            if (s.admissionDate != null && left.isBefore(s.admissionDate))
                throw ApiException.bad("Date of leaving is before the admission date");
            s.leftOn = left;
            // "passed out" is how promotion marks a finished student: keep that mark
            if (!values.get("reason").isEmpty() && !YearService.PASSED_OUT.equals(s.leaveReason)) s.leaveReason = values.get("reason");
        }
        // giving a TC always sets a leaving date, so no more monthly fees are added
        if (s.leftOn == null) s.leftOn = LocalDate.parse(values.get("date").isEmpty() ? LocalDate.now(ZoneId.of("Asia/Kolkata")).toString() : values.get("date"));
        values.put("leftOn", text(s.leftOn));
        s.tcIssued = true;
        students.save(s);
        TcRecord r = records.findByStudentId(id).orElseGet(TcRecord::new);
        r.schoolId = s.schoolId;
        r.studentId = s.id;
        try { r.dataEnc = crypto.encrypt(json.writeValueAsString(values)); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
        records.save(r);
        return new View(true, values);
    }

    /** Undo a TC: the student shows everywhere again, with no saved TC. Fee records stay. */
    @DeleteMapping
    @org.springframework.transaction.annotation.Transactional
    public Map<String, String> undo(@PathVariable Long id) {
        Student s = student(id);
        s.tcIssued = false;
        // a student passed out by class promotion stays passed out: only the TC is removed
        if (!YearService.PASSED_OUT.equals(s.leaveReason)) {
            s.leftOn = null;
            s.leaveReason = null;
        }
        students.save(s);
        records.findByStudentId(id).ifPresent(records::delete);
        return Map.of("message", "TC undone");
    }

    /** The saved values for the PDF. Fails with a clear message when they are not saved or not complete. */
    Map<String, String> forPrint(Long studentId) {
        Map<String, String> values = records.findByStudentId(studentId).map(this::read)
                .orElseThrow(() -> ApiException.bad("Fill in and save the TC details first"));
        String missing = FIELDS.entrySet().stream()
                .filter(f -> !OPTIONAL.contains(f.getKey()) && !f.getKey().equals("leftOn"))
                .filter(f -> values.getOrDefault(f.getKey(), "").isBlank())
                .map(Map.Entry::getValue).collect(Collectors.joining(", "));
        if (!missing.isEmpty()) throw ApiException.bad("Fill these TC fields first: " + missing);
        return values;
    }

    private Student student(Long id) {
        return students.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Student"));
    }

    private Map<String, String> read(TcRecord r) {
        try { return json.readValue(crypto.decrypt(r.dataEnc), new TypeReference<LinkedHashMap<String, String>>() {}); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    private static String text(Object o) { return o == null ? "" : String.valueOf(o); }

    /** What can be filled in from the school records. Everything stays editable; blanks are asked for on screen. */
    private Map<String, String> defaults(Student s) {
        Map<?, ?> d = (Map<?, ?>) schoolController.studentOne(s.id).get("details");
        Map<String, String> v = new LinkedHashMap<>();
        FIELDS.keySet().forEach(k -> v.put(k, ""));
        String today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();
        v.put("admissionNo", text(s.admissionNo));
        v.put("tcNo", "TC-" + s.schoolId + "-" + s.id);
        v.put("date", today);
        v.put("issueDate", today);
        v.put("studentName", text(s.name));
        v.put("fatherName", text(d.get("fatherName")));
        v.put("motherName", text(d.get("motherName")));
        v.put("dob", text(s.dob));
        v.put("nationality", "India".equalsIgnoreCase(text(d.get("country"))) ? "Indian" : "");
        v.put("category", text(d.get("category")));
        v.put("admissionDate", text(s.admissionDate));
        v.put("lastClass", classes.findById(s.classId).map(c -> c.name + " - " + c.section).orElse(""));
        String names = subjects.findBySchoolIdAndClassId(s.schoolId, s.classId).stream().map(x -> x.name).collect(Collectors.joining(", "));
        v.put("subjects", names.length() > MAX_LENGTH ? names.substring(0, MAX_LENGTH) : names);
        Object dues = money.studentFees(s.id).get("dues");
        if (dues instanceof java.math.BigDecimal b) v.put("duesPaid", b.signum() > 0 ? "No" : "Yes");
        v.put("conduct", "Good");
        v.put("reason", YearService.PASSED_OUT.equals(s.leaveReason) ? "" : text(s.leaveReason));
        return v;
    }
}
