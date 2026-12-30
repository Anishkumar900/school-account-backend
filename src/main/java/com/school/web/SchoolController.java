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
    @org.springframework.beans.factory.annotation.Autowired
    private Repos.TcRecords tcRecords;
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    @org.springframework.beans.factory.annotation.Autowired
    private Repos.Histories histories;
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
    private final Repos.TransportPoints points;
    private final CryptoService crypto;
    private final ImageService images;
    private final MailService mail;
    private final ObjectMapper json;
    private final FamilyService familyLinks;
    private final ServiceBilling billing;

    public SchoolController(Tenant tenant, Repos.Schools schools, Repos.Classes classes, Repos.Students students,
                            Repos.Subjects subjects, Repos.Exams exams, Repos.StaffRepo staff,
                            Repos.FeeReceipts receipts, Repos.SalarySlips slips, Repos.Marks marks, Repos.TransportPoints points,
                            CryptoService crypto, ImageService images, MailService mail, ObjectMapper json, ServiceBilling billing, FamilyService familyLinks) {
        this.familyLinks = familyLinks;
        this.billing = billing;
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
        this.points = points;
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
        String sel = years.selected();
        BigDecimal collected = receipts.findBySchoolId(sid).stream()
                .filter(r -> sel == null ? r.paidOn.toString().startsWith(month) : sel.equals(com.school.service.YearService.of(r.paidOn))).map(r -> r.paid).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal salary = slips.findBySchoolId(sid).stream()
                .filter(r -> sel == null ? r.paidOn.toString().startsWith(month) : sel.equals(com.school.service.YearService.of(r.paidOn))).map(r -> Calc.paidOrNet(r.paidAmount, r.netPay)).reduce(BigDecimal.ZERO, BigDecimal::add);
        return Map.of("classes", classes.countBySchoolId(sid),
                "students", years.list(students.findBySchoolIdAndActiveTrue(sid), null, true).size(),
                "staff", staff.countBySchoolIdAndActiveTrue(sid),
                "feesThisMonth", collected, "salaryThisMonth", salary);
    }

    // ---- classes ----

    private SchoolClass schoolClass(Long id) {
        return classes.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Class"));
    }

    @GetMapping("/classes")
    public List<Map<String, Object>> classList() {
        Long sid = tenant.id();
        var roll = years.list(students.findBySchoolIdAndActiveTrue(sid), null, true);
        return classes.findBySchoolId(sid).stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id);
            m.put("name", c.name);
            m.put("section", c.section);
            m.put("monthlyFee", c.monthlyFee);
            m.put("students", inClass(roll, c.id).size());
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
                || histories.findBySchoolId(c.schoolId).stream().anyMatch(h -> id.equals(h.classId))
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

    private static List<Student> inClass(List<Student> list, Long classId) {
        return classId == null ? list : list.stream().filter(s -> classId.equals(s.classId)).toList();
    }

    @GetMapping("/students")
    public List<Student> studentList(@RequestParam(required = false) Long classId) {
        return inClass(years.list(students.findBySchoolIdAndActiveTrue(tenant.id()), null, classId != null), classId);
    }

    /** The highest admission no already used in every session, shown while adding a student. Includes students who have left. */
    @GetMapping("/students/last-admission-nos")
    public List<Map<String, String>> lastAdmissionNos() {
        Map<String, String> last = new TreeMap<>(Comparator.reverseOrder());
        for (Student s : students.findBySchoolId(tenant.id())) {
            if (s.admissionNo == null) continue;
            String session = s.session != null && !s.session.isBlank() ? s.session
                    : s.admissionDate != null ? ExpenseController.sessionOf(s.admissionDate) : null;
            if (session == null) continue;
            last.merge(session, s.admissionNo, (a, b) -> com.school.service.Calc.compareAdmissionNo(a, b) >= 0 ? a : b);
        }
        return last.entrySet().stream().map(e -> Map.of("session", e.getKey(), "admissionNo", e.getValue())).toList();
    }

    @GetMapping("/students/{id}")
    public Map<String, Object> studentOne(@PathVariable Long id) {
        Student s = years.view(student(id), years.selected());
        return withDetails(s, s.detailsEnc);
    }

    /** Columns of the full student export. The header names are the same ones the CSV import understands, so the file can be imported into another school as it is. */
    private static final String[][] EXPORT_COLS = {
            {"Adm No", "admissionNo"}, {"Roll No", "rollNo"}, {"Student Name", "name"}, {"Date Of Birth", "dob"},
            {"Gender", "d:gender"}, {"Class", "class"}, {"Section", "section"}, {"Session", "session"},
            {"Blood Group", "d:bloodGroup"}, {"Category", "d:category"}, {"Religion", "d:religion"}, {"Aadhar No", "d:aadhaarNo"},
            {"Country", "d:country"}, {"Email", "email"}, {"ID Type", "d:idType"}, {"ID Number", "d:idNumber"},
            {"Father's Name", "d:fatherName"}, {"Father Qualification", "d:fatherQualification"}, {"Father Occupation", "d:fatherOccupation"},
            {"Father Income", "d:fatherIncome"}, {"Father Mobile", "d:fatherMobile"}, {"Father Whatsapp", "d:fatherWhatsapp"},
            {"Mother's Name", "d:motherName"}, {"Mother Qualification", "d:motherQualification"}, {"Mother Occupation", "d:motherOccupation"},
            {"Mother Income", "d:motherIncome"}, {"Mother Mobile", "d:motherMobile"}, {"Mother Whatsapp", "d:motherWhatsapp"},
            {"Present Address", "d:presentAddress"}, {"Present Landmark", "d:presentLandmark"}, {"Present District", "d:presentDistrict"},
            {"Present City", "d:presentCity"}, {"Present State", "d:presentState"}, {"Present Pincode", "d:presentPincode"},
            {"Permanent Address", "d:permanentAddress"}, {"Permanent Landmark", "d:permanentLandmark"}, {"Permanent District", "d:permanentDistrict"},
            {"Permanent City", "d:permanentCity"}, {"Permanent State", "d:permanentState"}, {"Permanent Pincode", "d:permanentPincode"},
            {"Previous School", "d:previousSchool"}, {"Previous Class", "d:previousClass"}, {"Passing Year", "d:passingYear"},
            {"TC No", "d:tcNo"}, {"UDISE Code", "d:udiseCode"}, {"Admission Date", "admissionDate"},
            {"Tuition Fee", "tuitionFee"}, {"Transport Fee", "transportFee"}, {"Transport Route", "d:transportRoute"}, {"Hostel Fee", "hostelFee"},
            {"Discount", "discountPercent"}, {"Opening Dues", "openingDues"}, {"Free Student", "freeStudent"},
            {"Class Category", "d:classCategory"}, {"Student Type", "d:studentType"}, {"RTE", "d:rte"}, {"Medical History", "d:medicalHistory"},
            {"PEN", "d:pen"}, {"Minority", "d:minority"}, {"APAAR ID", "d:apaarId"}, {"Height", "d:height"}, {"Weight", "d:weight"}, {"Remark", "d:remark"},
    };

    /** Every student with all details (DOB, parents, address...), ready to be written as a CSV. Each row also has "_id" so the screen can keep only the students it shows. */
    @GetMapping("/students/export")
    public Map<String, Object> studentExport(@RequestParam(required = false) Long classId) {
        Long sid = tenant.id();
        Map<Long, SchoolClass> byId = new HashMap<>();
        for (SchoolClass c : classes.findBySchoolId(sid)) byId.put(c.id, c);
        var dateFmt = java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu");
        List<Student> list = inClass(years.list(students.findBySchoolIdAndActiveTrue(sid), null, classId != null), classId);
        List<Map<String, String>> rows = new ArrayList<>();
        for (Student st : list) {
            Map<String, String> d = readDetails(st.detailsEnc);
            SchoolClass c = byId.get(st.classId);
            Map<String, String> r = new LinkedHashMap<>();
            r.put("_id", String.valueOf(st.id));
            for (String[] col : EXPORT_COLS) {
                String k = col[1], v;
                if (k.startsWith("d:")) v = d.get(k.substring(2));
                else switch (k) {
                    case "admissionNo" -> v = st.admissionNo;
                    case "rollNo" -> v = st.rollNo;
                    case "name" -> v = st.name;
                    case "email" -> v = st.email;
                    case "session" -> v = st.session;
                    case "class" -> v = c == null ? null : c.name;
                    case "section" -> v = c == null ? null : c.section;
                    case "dob" -> v = st.dob == null ? null : st.dob.format(dateFmt);
                    case "admissionDate" -> v = st.admissionDate == null ? null : st.admissionDate.format(dateFmt);
                    case "tuitionFee" -> v = money(st.tuitionFee);
                    case "transportFee" -> v = money(st.transportFee);
                    case "hostelFee" -> v = money(st.hostelFee);
                    case "discountPercent" -> v = money(st.discountPercent);
                    case "openingDues" -> v = money(st.openingDues);
                    case "freeStudent" -> v = st.freeStudent ? "Yes" : "No";
                    default -> v = null;
                }
                r.put(col[0], v == null ? "" : v);
            }
            rows.add(r);
        }
        return Map.of("rows", rows);
    }

    private static String money(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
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
        if (in.transportPointId() != null) {
            // a pickup point is chosen: its fee is added to the monthly bill automatically
            TransportPoint tp = points.findByIdAndSchoolId(in.transportPointId(), tenant.id())
                    .orElseThrow(() -> ApiException.bad("That pickup point does not exist"));
            s.transportPointId = tp.id;
            s.transportFee = tp.fee;
        } else {
            // no point = no transport (or a fee typed by hand, as before)
            s.transportPointId = null;
            s.transportFee = in.transportFee();
        }
        s.hostelFee = in.hostelFee();
        s.discountPercent = in.discountPercent();
        s.freeStudent = in.freeStudent();
        s.openingDues = in.openingDues();
        s.detailsEnc = writeDetails(in.details());
        boolean isNew = s.id == null;
        students.save(s);
        // a new admission bills transport / hostel from the admission day; an edit takes effect from today
        billing.sync(s, isNew ? s.admissionDate : LocalDate.now());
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
        familyLinks.unlink(s);   // a sister or brother stays linked only while at least two children remain
        receipts.deleteAll(receipts.findByStudentIdOrderByIdDesc(id));
        billing.deleteAllOf(id);
        histories.deleteAll(histories.findByStudentId(id));
        marks.deleteAll(marks.findByStudentId(id));
        tcRecords.findByStudentId(id).ifPresent(tcRecords::delete);
        students.delete(s);
        for (String url : new String[]{s.photoUrl, s.fatherPhotoUrl, s.motherPhotoUrl, s.idFrontUrl, s.idBackUrl}) images.delete(url);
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
        if (!List.of("student", "father", "mother", "idfront", "idback").contains(who)) throw ApiException.bad("Unknown photo type");
        String url = images.upload(file, "school-" + s.schoolId + "/students");
        images.delete(switch (who) {
            case "student" -> s.photoUrl; case "father" -> s.fatherPhotoUrl; case "mother" -> s.motherPhotoUrl;
            case "idfront" -> s.idFrontUrl; default -> s.idBackUrl; });
        switch (who) {
            case "student" -> s.photoUrl = url;
            case "father" -> s.fatherPhotoUrl = url;
            case "mother" -> s.motherPhotoUrl = url;
            case "idfront" -> s.idFrontUrl = url;
            default -> s.idBackUrl = url;
        }
        students.save(s);
        return Map.of("url", url, "message", "Photo uploaded");
    }

    // ---- CSV import (one class or the whole school) ----

    /** Columns of the admission form that go into the encrypted details. Anything else in a file is ignored. */
    private static final Set<String> DETAIL_KEYS = Set.of("gender", "bloodGroup", "category", "religion", "aadhaarNo", "country",
            "idType", "idNumber",
            "fatherName", "fatherQualification", "fatherOccupation", "fatherIncome", "fatherMobile", "fatherWhatsapp",
            "motherName", "motherQualification", "motherOccupation", "motherIncome", "motherMobile", "motherWhatsapp",
            "presentAddress", "presentLandmark", "presentDistrict", "presentCity", "presentState", "presentPincode",
            "permanentAddress", "permanentLandmark", "permanentDistrict", "permanentCity", "permanentState", "permanentPincode",
            "previousSchool", "previousClass", "passingYear", "tcNo", "udiseCode", "transportRoute",
            "classCategory", "studentType", "rte", "medicalHistory", "pen", "minority", "apaarId", "height", "weight", "remark");
    private static final Set<String> DIGIT_KEYS = Set.of("aadhaarNo", "fatherMobile", "motherMobile", "fatherWhatsapp", "motherWhatsapp",
            "presentPincode", "permanentPincode");
    private static final List<java.time.format.DateTimeFormatter> DATE_FORMATS = java.util.stream.Stream.of("uuuu-M-d", "d/M/uuuu", "d-M-uuuu", "d.M.uuuu")
            .map(f -> java.time.format.DateTimeFormatter.ofPattern(f).withResolverStyle(java.time.format.ResolverStyle.STRICT)).toList();

    private static String cell(Map<String, String> row, String key) {
        String v = row.get(key);
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static LocalDate parseDate(String s, String label) {
        if (s == null) return null;
        for (var f : DATE_FORMATS) {
            try { return LocalDate.parse(s, f); } catch (java.time.format.DateTimeParseException ignored) { /* try next */ }
        }
        throw ApiException.bad(label + " \"" + s + "\" is not a date. Use dd/mm/yyyy");
    }

    private static BigDecimal parseMoney(String s, String label) {
        if (s == null) return null;
        try {
            BigDecimal v = new BigDecimal(s.replace(",", "").replace("\u20B9", "").trim());
            if (v.signum() < 0) throw new NumberFormatException();
            return v;
        } catch (NumberFormatException e) { throw ApiException.bad(label + " \"" + s + "\" is not a number"); }
    }

    private static String normClass(String s) {
        String n = s == null ? "" : s.toLowerCase().replaceAll("[^a-z0-9]", "");
        String cut = n.replaceFirst("^class", "");
        return cut.isEmpty() ? n : cut;
    }

    /** Finds the class of a row from its Class (and Section) columns: "4" + "A", "Class 4" + "A" or "Class 4 - A". */
    private static SchoolClass pickClass(List<SchoolClass> all, String cls, String sec) {
        if (cls == null) throw ApiException.bad("Class is empty. Add a Class column or choose a class before importing");
        String c = normClass(cls), s = normClass(sec);
        List<SchoolClass> hit = all.stream().filter(x -> {
            String n = normClass(x.name), sc = normClass(x.section);
            return s.isEmpty() ? n.equals(c) || c.equals(n + sc) : (n.equals(c) && sc.equals(s)) || c.equals(n + sc) && s.equals(sc);
        }).toList();
        String shown = cls + (sec == null ? "" : " " + sec);
        if (hit.isEmpty()) throw ApiException.bad("Class \"" + shown + "\" does not exist. Create it first");
        if (hit.size() > 1) throw ApiException.bad("Class \"" + shown + "\" has several sections. Add a Section column");
        return hit.get(0);
    }

    @PostMapping("/students/import")
    public Map<String, Object> importStudents(@Valid @RequestBody Dto.StudentImport in) {
        Long sid = tenant.id();
        boolean dry = Boolean.TRUE.equals(in.dryRun());
        SchoolClass fixed = in.classId() == null ? null : schoolClass(in.classId());
        List<SchoolClass> all = fixed == null ? classes.findBySchoolId(sid) : List.of(fixed);
        Set<String> taken = new HashSet<>();
        for (Student x : students.findBySchoolId(sid)) taken.add(x.admissionNo);

        int added = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        int index = 0;
        for (Map<String, String> row : in.rows()) {
            index++;
            String line = cell(row, "_line") != null ? cell(row, "_line") : String.valueOf(index + 1);
            try {
                String adm = cell(row, "admissionNo");
                String name = cell(row, "name");
                if (adm == null) throw ApiException.bad("Admission no is empty");
                if (name == null) throw ApiException.bad("Student name is empty");
                if (name.length() > 100) throw ApiException.bad("Student name is longer than 100 letters");
                if (taken.contains(adm)) throw ApiException.bad("Admission no " + adm + " already exists");
                SchoolClass c = fixed != null ? fixed : pickClass(all, cell(row, "class"), cell(row, "section"));

                Student s = new Student();
                s.schoolId = sid;
                s.classId = c.id;
                s.admissionNo = adm;
                s.rollNo = cell(row, "rollNo");
                s.name = name;
                s.email = cell(row, "email");
                if (s.email != null && !s.email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) throw ApiException.bad("Email \"" + s.email + "\" is not valid");
                s.dob = parseDate(cell(row, "dob"), "Date of birth");
                if (s.dob == null) throw ApiException.bad("Date of birth is empty");
                if (!s.dob.isBefore(LocalDate.now())) throw ApiException.bad("Date of birth must be in the past");
                s.admissionDate = parseDate(cell(row, "admissionDate"), "Admission date");
                if (s.admissionDate == null) s.admissionDate = LocalDate.now();
                s.session = cell(row, "session") != null ? cell(row, "session") : in.session();
                s.tuitionFee = parseMoney(cell(row, "tuitionFee"), "Tuition fee");
                if (s.tuitionFee == null) s.tuitionFee = c.monthlyFee;
                s.transportFee = parseMoney(cell(row, "transportFee"), "Transport fee");
                s.hostelFee = parseMoney(cell(row, "hostelFee"), "Hostel fee");
                s.openingDues = parseMoney(cell(row, "openingDues"), "Old dues");
                s.discountPercent = parseMoney(cell(row, "discountPercent"), "Discount");
                if (s.discountPercent != null && s.discountPercent.compareTo(BigDecimal.valueOf(100)) > 0) throw ApiException.bad("Discount cannot be more than 100");
                String free = cell(row, "freeStudent");
                s.freeStudent = free != null && List.of("yes", "y", "true", "1").contains(free.toLowerCase());

                Map<String, String> details = new LinkedHashMap<>();
                for (String k : DETAIL_KEYS) {
                    String v = cell(row, k);
                    if (v == null) continue;
                    if (DIGIT_KEYS.contains(k)) v = v.replaceAll("[^0-9]", "");
                    if (!v.isEmpty()) details.put(k, v);
                }
                // permanent address left empty = same as present
                if (details.keySet().stream().noneMatch(k -> k.startsWith("permanent")))
                    for (String k : List.of("Address", "Landmark", "District", "City", "State", "Pincode"))
                        if (details.containsKey("present" + k)) details.put("permanent" + k, details.get("present" + k));
                if (!details.containsKey("country")) details.put("country", "India");
                s.detailsEnc = writeDetails(details);

                if (!dry) { students.save(s); billing.sync(s, s.admissionDate); }
                taken.add(adm);
                added++;
            } catch (ApiException e) {
                if (errors.size() < 200) errors.add(Map.of("row", line, "admissionNo", String.valueOf(cell(row, "admissionNo")),
                        "name", String.valueOf(cell(row, "name")), "message", e.getMessage()));
            } catch (Exception e) {
                if (errors.size() < 200) errors.add(Map.of("row", line, "admissionNo", String.valueOf(cell(row, "admissionNo")),
                        "name", String.valueOf(cell(row, "name")), "message", "Could not save this row"));
            }
        }
        int failed = in.rows().size() - added;
        String msg = dry ? added + " of " + in.rows().size() + " students are ready to import"
                : added + " students added" + (failed > 0 ? ", " + failed + " skipped" : "");
        return Map.of("added", added, "failed", failed, "total", in.rows().size(), "dryRun", dry, "errors", errors, "message", msg);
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
        if (in.leftOn() != null && in.leftOn().isBefore(in.joiningDate())) throw ApiException.bad("Last working day is before the joining date");
        s.leftOn = in.leftOn();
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
