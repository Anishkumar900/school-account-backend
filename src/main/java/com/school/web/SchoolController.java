package com.school.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** Settings, dashboard, classes, students and staff of one school. */
@RestController
@RequestMapping("/api/school")
public class SchoolController {
    private final Tenant tenant;
    private final Repos.Schools schools;
    private final Repos.Classes classes;
    private final Repos.Students students;
    private final Repos.Subjects subjects;
    private final Repos.Exams exams;
    private final Repos.StaffRepo staff;
    private final Repos.FeeReceipts receipts;
    private final Repos.SalarySlips slips;
    private final Repos.Marks marks;
    private final CryptoService crypto;
    private final ImageService images;
    private final MailService mail;
    private final ObjectMapper json;

    public SchoolController(Tenant tenant, Repos.Schools schools, Repos.Classes classes, Repos.Students students,
                            Repos.Subjects subjects, Repos.Exams exams, Repos.StaffRepo staff,
                            Repos.FeeReceipts receipts, Repos.SalarySlips slips, Repos.Marks marks, CryptoService crypto,
                            ImageService images, MailService mail, ObjectMapper json) {
        this.tenant = tenant;
        this.schools = schools;
        this.classes = classes;
        this.students = students;
        this.subjects = subjects;
        this.exams = exams;
        this.staff = staff;
        this.receipts = receipts;
        this.slips = slips;
        this.marks = marks;
        this.crypto = crypto;
        this.images = images;
        this.mail = mail;
        this.json = json;
    }

    // ---- profile, logo, email settings ----

    @GetMapping("/profile")
    public School profile() { return tenant.school(); }

    @PostMapping("/logo")
    public School logo(@RequestParam("file") MultipartFile file) {
        School s = tenant.school();
        String old = s.logoUrl;
        s.logoUrl = images.upload(file, "school-" + s.id);
        School saved = schools.save(s);
        images.delete(old);
        return saved;
    }

    @DeleteMapping("/logo")
    public School removeLogo() {
        School s = tenant.school();
        String old = s.logoUrl;
        s.logoUrl = null;
        School saved = schools.save(s);
        images.delete(old);
        return saved;
    }

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard() {
        Long sid = tenant.id();
        String month = LocalDate.now().toString().substring(0, 7);
        BigDecimal collected = receipts.findBySchoolId(sid).stream()
                .filter(r -> r.paidOn.toString().startsWith(month)).map(r -> r.paid).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal salary = slips.findBySchoolId(sid).stream()
                .filter(r -> r.paidOn.toString().startsWith(month)).map(r -> Calc.paidOrNet(r.paidAmount, r.netPay)).reduce(BigDecimal.ZERO, BigDecimal::add);
        return Map.of("classes", classes.findBySchoolId(sid).size(),
                "students", students.findBySchoolIdAndActiveTrue(sid).size(),
                "staff", staff.findBySchoolId(sid).stream().filter(x -> x.active).count(),
                "feesThisMonth", collected, "salaryThisMonth", salary);
    }

    // ---- classes ----

    private SchoolClass schoolClass(Long id) {
        return classes.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Class"));
    }

    @GetMapping("/classes")
    public List<Map<String, Object>> classList() {
        Long sid = tenant.id();
        return classes.findBySchoolId(sid).stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id);
            m.put("name", c.name);
            m.put("section", c.section);
            m.put("monthlyFee", c.monthlyFee);
            m.put("students", students.countBySchoolIdAndClassIdAndActiveTrue(sid, c.id));
            return m;
        }).toList();
    }

    private SchoolClass saveClass(SchoolClass c, Dto.ClassIn in) {
        c.schoolId = tenant.id();
        c.name = in.name().trim();
        c.section = in.section().trim();
        c.monthlyFee = in.monthlyFee();
        return classes.save(c);
    }

    @PostMapping("/classes")
    public SchoolClass addClass(@Valid @RequestBody Dto.ClassIn in) { return saveClass(new SchoolClass(), in); }

    @PutMapping("/classes/{id}")
    public SchoolClass editClass(@PathVariable Long id, @Valid @RequestBody Dto.ClassIn in) {
        return saveClass(schoolClass(id), in);
    }

    @DeleteMapping("/classes/{id}")
    public Map<String, String> deleteClass(@PathVariable Long id) {
        SchoolClass c = schoolClass(id);
        boolean used = students.findBySchoolId(c.schoolId).stream().anyMatch(s -> id.equals(s.classId))
                || !subjects.findBySchoolIdAndClassId(c.schoolId, id).isEmpty()
                || !exams.findBySchoolIdAndClassId(c.schoolId, id).isEmpty();
        if (used) throw ApiException.conflict("This class has students, subjects or exams, so it cannot be deleted");
        classes.delete(c);
        return Map.of("message", "Class deleted");
    }

    // ---- students ----

    private Student student(Long id) {
        return students.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Student"));
    }

    private Map<String, String> readDetails(String enc) {
        if (enc == null) return Map.of();
        try { return json.readValue(crypto.decrypt(enc), new TypeReference<Map<String, String>>() {}); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    private String writeDetails(Map<String, String> details) {
        if (details == null) return null;
        check(details, "aadhaarNo", "\\d{12}", "Aadhaar must be 12 digits");
        for (String k : List.of("fatherMobile", "motherMobile", "fatherWhatsapp", "motherWhatsapp"))
            check(details, k, "\\d{10}", k + " must be 10 digits");
        for (String k : List.of("presentPincode", "permanentPincode"))
            check(details, k, "\\d{6}", "Pincode must be 6 digits");
        try { return crypto.encrypt(json.writeValueAsString(details)); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    private static void check(Map<String, String> d, String key, String regex, String message) {
        String v = d.get(key);
        if (v != null && !v.isBlank() && !v.matches(regex)) throw ApiException.bad(message);
    }

    private Map<String, Object> withDetails(Object entity, String enc) {
        Map<String, Object> m = json.convertValue(entity, new TypeReference<LinkedHashMap<String, Object>>() {});
        m.put("details", readDetails(enc));
        return m;
    }

    @GetMapping("/students")
    public List<Student> studentList(@RequestParam(required = false) Long classId) {
        return classId == null ? students.findBySchoolIdAndActiveTrue(tenant.id())
                : students.findBySchoolIdAndClassIdAndActiveTrue(tenant.id(), classId);
    }

    @GetMapping("/students/{id}")
    public Map<String, Object> studentOne(@PathVariable Long id) {
        Student s = student(id);
        return withDetails(s, s.detailsEnc);
    }

    private Map<String, Object> saveStudent(Student s, Dto.StudentIn in) {
        SchoolClass c = schoolClass(in.classId());
        s.schoolId = tenant.id();
        s.classId = c.id;
        s.admissionNo = in.admissionNo().trim();
        s.rollNo = in.rollNo();
        s.name = in.name().trim();
        s.email = in.email() == null || in.email().isBlank() ? null : in.email();
        s.dob = in.dob();
        s.admissionDate = in.admissionDate();
        s.session = in.session();
        s.tuitionFee = in.tuitionFee() == null ? c.monthlyFee : in.tuitionFee();
        s.transportFee = in.transportFee();
        s.hostelFee = in.hostelFee();
        s.discountPercent = in.discountPercent();
        s.freeStudent = in.freeStudent();
        s.openingDues = in.openingDues();
        s.detailsEnc = writeDetails(in.details());
        students.save(s);
        return withDetails(s, s.detailsEnc);
    }

    @PostMapping("/students")
    public Map<String, Object> addStudent(@Valid @RequestBody Dto.StudentIn in) { return saveStudent(new Student(), in); }

    @PutMapping("/students/{id}")
    public Map<String, Object> editStudent(@PathVariable Long id, @Valid @RequestBody Dto.StudentIn in) {
        return saveStudent(student(id), in);
    }

    /** Really deletes the student from the database, with the fee receipts, marks and photos of that student. */
    @DeleteMapping("/students/{id}")
    @org.springframework.transaction.annotation.Transactional
    public Map<String, String> deleteStudent(@PathVariable Long id) {
        Student s = student(id);
        receipts.deleteAll(receipts.findByStudentIdOrderByIdDesc(id));
        marks.deleteAll(marks.findByStudentId(id));
        students.delete(s);
        for (String url : new String[]{s.photoUrl, s.fatherPhotoUrl, s.motherPhotoUrl}) images.delete(url);
        return Map.of("message", "Student deleted with all fee and exam records");
    }

    /** Needed before a Transfer Certificate. */
    @PostMapping("/students/{id}/leave")
    public Map<String, String> leave(@PathVariable Long id, @Valid @RequestBody Dto.Leave in) {
        Student s = student(id);
        s.leftOn = in.leftOn();
        s.leaveReason = in.reason();
        students.save(s);
        return Map.of("message", "Leaving details saved. You can now create the TC");
    }

    @PostMapping("/students/{id}/photo/{who}")
    public Map<String, String> photo(@PathVariable Long id, @PathVariable String who, @RequestParam("file") MultipartFile file) {
        Student s = student(id);
        if (!List.of("student", "father", "mother").contains(who)) throw ApiException.bad("Unknown photo type");
        String url = images.upload(file, "school-" + s.schoolId + "/students");
        images.delete(switch (who) { case "student" -> s.photoUrl; case "father" -> s.fatherPhotoUrl; default -> s.motherPhotoUrl; });
        switch (who) {
            case "student" -> s.photoUrl = url;
            case "father" -> s.fatherPhotoUrl = url;
            default -> s.motherPhotoUrl = url;
        }
        students.save(s);
        return Map.of("url", url, "message", "Photo uploaded");
    }

    // ---- staff ----

    private Staff member(Long id) {
        return staff.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Staff member"));
    }

    @GetMapping("/staff")
    public List<Map<String, Object>> staffList() {
        return staff.findBySchoolId(tenant.id()).stream().filter(s -> s.active)
                .map(s -> withDetails(s, s.detailsEnc)).toList();
    }

    private Map<String, Object> saveStaff(Staff s, Dto.StaffIn in) {
        s.schoolId = tenant.id();
        s.name = in.name();
        s.category = in.category();
        s.designation = in.designation();
        s.email = in.email() == null || in.email().isBlank() ? null : in.email();
        s.phone = in.phone();
        s.joiningDate = in.joiningDate();
        s.monthlySalary = in.monthlySalary();
        s.detailsEnc = writeDetails(in.details());
        staff.save(s);
        return withDetails(s, s.detailsEnc);
    }

    @PostMapping("/staff")
    public Map<String, Object> addStaff(@Valid @RequestBody Dto.StaffIn in) { return saveStaff(new Staff(), in); }

    @PutMapping("/staff/{id}")
    public Map<String, Object> editStaff(@PathVariable Long id, @Valid @RequestBody Dto.StaffIn in) {
        return saveStaff(member(id), in);
    }

    /** Really deletes the staff member from the database, with all salary slips and the photo. */
    @DeleteMapping("/staff/{id}")
    @org.springframework.transaction.annotation.Transactional
    public Map<String, String> deleteStaff(@PathVariable Long id) {
        Staff s = member(id);
        slips.deleteAll(slips.findByStaffIdOrderBySalaryMonthDesc(id));
        staff.delete(s);
        images.delete(s.photoUrl);
        return Map.of("message", "Staff member deleted with all salary records");
    }

    @PostMapping("/staff/{id}/photo")
    public Map<String, String> staffPhoto(@PathVariable Long id, @RequestParam("file") MultipartFile file) {
        Staff s = member(id);
        String old = s.photoUrl;
        s.photoUrl = images.upload(file, "school-" + s.schoolId + "/staff");
        staff.save(s);
        images.delete(old);
        return Map.of("url", s.photoUrl, "message", "Photo uploaded");
    }
}
