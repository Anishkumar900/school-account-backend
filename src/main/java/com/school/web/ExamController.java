package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.*;
import jakarta.validation.Valid;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.*;

@RestController
@RequestMapping("/api/school")
public class ExamController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    private final Tenant tenant;
    private final Repos.Classes classes;
    private final Repos.Students students;
    private final Repos.Subjects subjects;
    private final Repos.Exams exams;
    private final Repos.Marks marks;

    public ExamController(Tenant tenant, Repos.Classes classes, Repos.Students students, Repos.Subjects subjects,
                          Repos.Exams exams, Repos.Marks marks) {
        this.tenant = tenant;
        this.classes = classes;
        this.students = students;
        this.subjects = subjects;
        this.exams = exams;
        this.marks = marks;
    }

    private Long classId(Long id) {
        return classes.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Class")).id;
    }
    private Exam exam(Long id) {
        return exams.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Exam"));
    }
    private Subject subject(Long id) {
        return subjects.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Subject"));
    }

    // ---- subjects (each class has its own list) ----

    @GetMapping("/classes/{cid}/subjects")
    public List<Subject> subjectList(@PathVariable Long cid) {
        return subjects.findBySchoolIdAndClassId(tenant.id(), classId(cid));
    }

    private Subject saveSubject(Subject s, Dto.SubjectIn in) {
        if (in.passMarks() > in.maxMarks()) throw ApiException.bad("Pass marks cannot be more than maximum marks");
        if (s.id != null && marks.findBySubjectId(s.id).stream()
                .anyMatch(m -> m.obtained != null && m.obtained.intValue() > in.maxMarks()))
            throw ApiException.conflict("Some entered marks are higher than the new maximum");
        s.name = in.name().trim();
        s.maxMarks = in.maxMarks();
        s.passMarks = in.passMarks();
        return subjects.save(s);
    }

    @PostMapping("/classes/{cid}/subjects")
    public Subject addSubject(@PathVariable Long cid, @Valid @RequestBody Dto.SubjectIn in) {
        Subject s = new Subject();
        s.schoolId = tenant.id();
        s.classId = classId(cid);
        return saveSubject(s, in);
    }

    @PutMapping("/subjects/{id}")
    public Subject editSubject(@PathVariable Long id, @Valid @RequestBody Dto.SubjectIn in) {
        return saveSubject(subject(id), in);
    }

    @DeleteMapping("/subjects/{id}")
    @Transactional
    public Map<String, String> deleteSubject(@PathVariable Long id) {
        Subject s = subject(id);
        marks.deleteAll(marks.findBySubjectId(id));
        subjects.delete(s);
        return Map.of("message", "Subject and its marks deleted");
    }

    // ---- exams ----

    @GetMapping("/classes/{cid}/exams")
    public List<Exam> examList(@PathVariable Long cid) {
        String sel = years.selected();
        return exams.findBySchoolIdAndClassId(tenant.id(), classId(cid)).stream()
                .filter(x -> sel == null || sel.equals(x.session)).toList();
    }

    private Exam saveExam(Exam e, Dto.ExamIn in) {
        e.name = in.name();
        e.type = in.type();
        e.session = in.session();
        Map<Long, java.time.LocalDate> dates = new LinkedHashMap<>();
        if (in.subjectDates() != null) {
            for (Subject s : subjects.findBySchoolIdAndClassId(e.schoolId, e.classId)) {
                java.time.LocalDate d = in.subjectDates().get(s.id);
                if (d != null) dates.put(s.id, d);
            }
        }
        e.subjectDates = Calc.subjectDatesJson(dates);
        // with subject dates, the exam starts on the day of the first paper
        e.examDate = dates.isEmpty() ? in.examDate() : Collections.min(dates.values());
        return exams.save(e);
    }

    @PostMapping("/classes/{cid}/exams")
    public Exam addExam(@PathVariable Long cid, @Valid @RequestBody Dto.ExamIn in) {
        Exam e = new Exam();
        e.schoolId = tenant.id();
        e.classId = classId(cid);
        return saveExam(e, in);
    }

    @PutMapping("/exams/{id}")
    public Exam editExam(@PathVariable Long id, @Valid @RequestBody Dto.ExamIn in) { return saveExam(exam(id), in); }

    @DeleteMapping("/exams/{id}")
    @Transactional
    public Map<String, String> deleteExam(@PathVariable Long id) {
        Exam e = exam(id);
        marks.deleteAll(marks.findByExamId(id));
        exams.delete(e);
        return Map.of("message", "Exam and its marks deleted");
    }

    // ---- marks ----

    @GetMapping("/exams/{id}/marks")
    public List<Mark> markList(@PathVariable Long id) { return marks.findByExamId(exam(id).id); }

    @PutMapping("/exams/{id}/marks")
    @Transactional
    public Map<String, String> saveMarks(@PathVariable Long id, @RequestBody List<Dto.MarkIn> in) {
        Exam e = exam(id);
        Map<String, Mark> existing = new HashMap<>();
        marks.findByExamId(id).forEach(m -> existing.put(m.studentId + ":" + m.subjectId, m));
        for (Dto.MarkIn row : in) {
            if (row == null || row.studentId() == null || row.subjectId() == null)
                throw ApiException.bad("Student and subject are required");
            Subject sub = subject(row.subjectId());
            Student st = students.findByIdAndSchoolId(row.studentId(), e.schoolId)
                    .orElseThrow(() -> ApiException.notFound("Student"));
            if (!sub.classId.equals(e.classId) || !asOf(st, e.session).classId.equals(e.classId))
                throw ApiException.bad("Student or subject is not in this exam's class");
            Mark m = existing.get(row.studentId() + ":" + row.subjectId());
            if (!row.absent() && row.obtained() == null) {
                if (m != null) marks.delete(m);
                continue;
            }
            if (!row.absent() && (row.obtained().signum() < 0 || row.obtained().intValue() > sub.maxMarks
                    || row.obtained().compareTo(BigDecimal.valueOf(sub.maxMarks)) > 0))
                throw ApiException.bad(st.name + " / " + sub.name + ": marks must be 0 to " + sub.maxMarks);
            if (m == null) {
                m = new Mark();
                m.schoolId = e.schoolId;
                m.examId = id;
                m.studentId = st.id;
                m.subjectId = sub.id;
            }
            m.absent = row.absent();
            m.obtained = row.absent() ? null : row.obtained();
            marks.save(m);
        }
        return Map.of("message", "Marks saved");
    }

    /** A student as they were when that exam's session was running. */
    private Student asOf(Student s, String session) {
        return years.closed(s.schoolId, session) ? years.view(s, session) : s;
    }

    // ---- results: totals, rank, topper, average ----

    public record Line(String subject, String obtained, int max, boolean passed) {}
    public record Result(Long examId, String exam, String type, List<Line> lines, double total, double max,
                         double percent, String grade, boolean passed) {}

    /** Only subjects with a mark (or absent) are counted. Returns null when nothing is entered. */
    Result result(Exam e, List<Subject> subs, List<Mark> studentMarks) {
        List<Line> lines = new ArrayList<>();
        double total = 0, max = 0;
        boolean passed = true;
        for (Subject s : subs) {
            Mark m = studentMarks.stream().filter(x -> x.subjectId.equals(s.id) && x.examId.equals(e.id)).findFirst().orElse(null);
            if (m == null) continue;
            double got = m.absent ? 0 : m.obtained.doubleValue();
            boolean ok = !m.absent && got >= s.passMarks;
            lines.add(new Line(s.name, m.absent ? "AB" : m.obtained.stripTrailingZeros().toPlainString(), s.maxMarks, ok));
            total += got;
            max += s.maxMarks;
            passed &= ok;
        }
        if (lines.isEmpty()) return null;
        double pct = Calc.percent(total, max);
        return new Result(e.id, e.name, e.type, lines, total, max, pct, passed ? Calc.grade(pct) : "F", passed);
    }

    @GetMapping("/exams/{id}/results")
    public Map<String, Object> results(@PathVariable Long id) {
        Exam e = exam(id);
        List<Subject> subs = subjects.findBySchoolIdAndClassId(e.schoolId, e.classId);
        List<Mark> all = marks.findByExamId(id);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Student s : years.list(students.findBySchoolIdAndActiveTrue(e.schoolId),
                years.closed(e.schoolId, e.session) ? e.session : null, true)) {
            if (!e.classId.equals(s.classId)) continue;
            Result r = result(e, subs, all.stream().filter(m -> m.studentId.equals(s.id)).toList());
            if (r == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("studentId", s.id);
            row.put("name", s.name);
            row.put("rollNo", s.rollNo);
            row.put("total", r.total());
            row.put("max", r.max());
            row.put("percent", r.percent());
            row.put("grade", r.grade());
            row.put("result", r.passed() ? "PASS" : "FAIL");
            rows.add(row);
        }
        rows.sort((a, b) -> Double.compare((double) b.get("percent"), (double) a.get("percent")));
        for (int i = 0; i < rows.size(); i++) {
            boolean tie = i > 0 && rows.get(i).get("percent").equals(rows.get(i - 1).get("percent"));
            rows.get(i).put("rank", tie ? rows.get(i - 1).get("rank") : i + 1); // equal marks share a rank
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("average", Math.round(rows.stream().mapToDouble(r -> (double) r.get("percent")).average().orElse(0) * 100) / 100.0);
        out.put("toppers", rows.stream().filter(r -> r.get("rank").equals(1)).map(r -> r.get("name")).toList());
        out.put("passed", rows.stream().filter(r -> "PASS".equals(r.get("result"))).count());
        out.put("failed", rows.stream().filter(r -> "FAIL".equals(r.get("result"))).count());
        return out;
    }

    /** Report for one exam (examId), one exam type (type=MONTHLY / YEARLY ...) or all exams (no filter). */
    @GetMapping("/students/{sid}/report")
    public List<Result> report(@PathVariable Long sid, @RequestParam(required = false) Long examId,
                               @RequestParam(required = false) String type) {
        Student s = students.findByIdAndSchoolId(sid, tenant.id()).orElseThrow(() -> ApiException.notFound("Student"));
        List<Mark> mine = marks.findByStudentId(sid);
        List<Subject> subs = subjects.findBySchoolId(s.schoolId);
        return exams.findBySchoolId(s.schoolId).stream()
                .filter(e -> examId == null || e.id.equals(examId))
                .filter(e -> examId != null || (years.selected() == null ? !years.closed(s.schoolId, e.session) : years.selected().equals(e.session)))
                .filter(e -> type == null || type.isBlank() || e.type.equalsIgnoreCase(type))
                .map(e -> result(e, subs, mine))
                .filter(Objects::nonNull)
                .toList();
    }
}
