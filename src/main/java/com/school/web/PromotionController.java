package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.ApiException;
import com.school.service.YearService;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/** Moves a whole school into the next session: next class and its fee, except students who are kept back. */
@RestController
@RequestMapping("/api/school/promotion")
public class PromotionController {
    private final Tenant tenant;
    private final Repos.Students students;
    private final Repos.Classes classes;
    private final Repos.Histories histories;
    private final Repos.Exams exams;
    private final Repos.Subjects subjects;
    private final Repos.Marks marks;

    public PromotionController(Tenant tenant, Repos.Students students, Repos.Classes classes, Repos.Histories histories,
                               Repos.Exams exams, Repos.Subjects subjects, Repos.Marks marks) {
        this.tenant = tenant;
        this.students = students;
        this.classes = classes;
        this.histories = histories;
        this.exams = exams;
        this.subjects = subjects;
        this.marks = marks;
    }

    /** targets: classId -> next classId, 0 = passed out of school. */
    public record In(String from, Map<Long, Long> targets, List<Long> detained) {}

    private static String next(String s) {
        int y = Integer.parseInt(s.substring(0, 4)) + 1;
        return y + "-" + (y + 1);
    }

    /** Only the running session, or the one just ended, can be promoted. */
    private static void checkFrom(String from) {
        if (!YearService.valid(from) || !(from.equals(YearService.current()) || next(from).equals(YearService.current())))
            throw ApiException.bad("Only the current or the last session can be promoted");
    }

    private List<Student> eligible(Long sid, String from) {
        return students.findBySchoolIdAndActiveTrue(sid).stream()
                .filter(s -> s.leftOn == null)
                .filter(s -> s.admissionDate == null || !s.admissionDate.isAfter(YearService.end(from)))
                .filter(s -> !(YearService.valid(s.session) && s.session.compareTo(from) > 0))
                .toList();
    }

    /** 1,2..12 / I..XII / "Class 4" / "4th" / Nursery, LKG, UKG. Null when the name is something else. */
    private static Integer level(String name) {
        String n = name == null ? "" : name.toLowerCase().replaceAll("[^a-z0-9]", "").replaceFirst("^(class|grade|std)", "");
        List<String> pre = List.of("playgroup", "nursery", "lkg", "ukg");
        if (pre.contains(n)) return pre.indexOf(n) - 3;
        List<String> roman = List.of("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x", "xi", "xii");
        if (roman.contains(n)) return roman.indexOf(n) + 1;
        return n.matches("\\d{1,2}(st|nd|rd|th)?") ? Integer.valueOf(n.replaceAll("[a-z]", "")) : null;
    }

    /** Suggested next class; null = the admin must choose. */
    private static Long suggest(SchoolClass c, List<SchoolClass> all) {
        Integer l = level(c.name);
        if (l == null) return null;
        List<SchoolClass> up = all.stream().filter(x -> level(x.name) != null && level(x.name) == l + 1).toList();
        if (up.isEmpty()) return l == 12 ? 0L : null;
        return up.stream().filter(x -> Objects.equals(x.section, c.section)).findFirst()
                .map(x -> x.id).orElse(up.size() == 1 ? up.get(0).id : null);
    }

    /** Students with a failed subject in a yearly / final exam of that session. Only a hint for the admin. */
    private Set<Long> failed(Long sid, String from) {
        Map<Long, Integer> pass = new HashMap<>();
        subjects.findBySchoolId(sid).forEach(s -> pass.put(s.id, s.passMarks));
        Set<Long> out = new HashSet<>();
        for (Exam e : exams.findBySchoolId(sid)) {
            String type = e.type == null ? "" : e.type.toUpperCase();
            if (!from.equals(e.session) || !(type.contains("YEAR") || type.contains("ANNUAL") || type.contains("FINAL"))) continue;
            for (Mark m : marks.findByExamId(e.id))
                if (m.absent || (m.obtained != null && m.obtained.intValue() < pass.getOrDefault(m.subjectId, 0))) out.add(m.studentId);
        }
        return out;
    }

    @GetMapping
    public Map<String, Object> preview(@RequestParam String from) {
        checkFrom(from);
        Long sid = tenant.id();
        List<SchoolClass> all = classes.findBySchoolId(sid);
        List<StudentHistory> saved = histories.findBySchoolId(sid);
        Set<Long> fail = failed(sid, from);
        List<Map<String, Object>> cl = all.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id);
            m.put("label", c.name + " - " + c.section);
            m.put("monthlyFee", c.monthlyFee);
            m.put("targetId", suggest(c, all));
            return m;
        }).toList();
        List<Map<String, Object>> st = eligible(sid, from).stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id);
            m.put("name", s.name);
            m.put("admissionNo", s.admissionNo);
            m.put("classId", s.classId);
            m.put("tuitionFee", s.tuitionFee);
            m.put("failed", fail.contains(s.id));
            return m;
        }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from);
        out.put("to", next(from));
        out.put("done", saved.stream().anyMatch(h -> h.session.equals(from)));
        out.put("canUndo", saved.stream().anyMatch(h -> h.session.equals(from))
                && saved.stream().noneMatch(h -> h.session.compareTo(from) > 0));
        out.put("classes", cl);
        out.put("students", st);
        return out;
    }

    @PostMapping
    @Transactional
    public synchronized Map<String, String> promote(@RequestBody In in) {
        checkFrom(in.from());
        Long sid = tenant.id();
        if (histories.findBySchoolId(sid).stream().anyMatch(h -> h.session.compareTo(in.from()) >= 0))
            throw ApiException.conflict("Session " + in.from() + " is already promoted");
        Map<Long, SchoolClass> byId = new HashMap<>();
        classes.findBySchoolId(sid).forEach(c -> byId.put(c.id, c));
        Set<Long> keep = in.detained() == null ? Set.of() : new HashSet<>(in.detained());
        List<Student> list = eligible(sid, in.from());
        if (list.isEmpty()) throw ApiException.bad("There are no students to promote");
        int up = 0, same = 0, out = 0;
        for (Student s : list) {
            Long target = in.targets() == null ? null : in.targets().get(s.classId);
            boolean detained = keep.contains(s.id);
            if (!detained && (target == null || (target != 0 && !byId.containsKey(target))))
                throw ApiException.bad("Choose the next class for every class that has students");
            StudentHistory h = new StudentHistory();
            h.schoolId = sid;
            h.studentId = s.id;
            h.session = in.from();
            h.result = detained ? "DETAINED" : target == 0 ? "PASSED_OUT" : "PROMOTED";
            h.classId = s.classId;
            h.rollNo = s.rollNo;
            h.studentSession = s.session;
            h.tuitionFee = s.tuitionFee;
            h.transportFee = s.transportFee;
            h.hostelFee = s.hostelFee;
            h.transportPointId = s.transportPointId;
            h.discountPercent = s.discountPercent;
            h.freeStudent = s.freeStudent;
            h.leftOn = s.leftOn;
            h.leaveReason = s.leaveReason;
            histories.save(h);
            if (detained) { s.session = next(in.from()); same++; }
            else if (target == 0) {
                s.leftOn = YearService.end(in.from());
                s.leaveReason = YearService.PASSED_OUT;
                out++;
            } else {
                s.classId = target;
                s.tuitionFee = byId.get(target).monthlyFee;
                s.session = next(in.from());
                up++;
            }
            students.save(s);
        }
        return Map.of("message", up + " promoted, " + same + " kept in the same class, " + out + " passed out");
    }

    /** Puts every student back as before the promotion. Receipts made since then are not changed. */
    @DeleteMapping
    @Transactional
    public synchronized Map<String, String> undo(@RequestParam String from) {
        Long sid = tenant.id();
        List<StudentHistory> saved = histories.findBySchoolId(sid);
        if (saved.stream().anyMatch(h -> h.session.compareTo(from) > 0)) throw ApiException.conflict("Undo the newer promotion first");
        List<StudentHistory> rows = saved.stream().filter(h -> h.session.equals(from)).toList();
        if (rows.isEmpty()) throw ApiException.bad("Session " + from + " was not promoted");
        for (StudentHistory h : rows) {
            students.findByIdAndSchoolId(h.studentId, sid).ifPresent(s -> {
                s.classId = h.classId;
                s.rollNo = h.rollNo;
                s.session = h.studentSession;
                s.tuitionFee = h.tuitionFee;
                s.leftOn = h.leftOn;
                s.leaveReason = h.leaveReason;
                students.save(s);
            });
        }
        histories.deleteAll(rows);
        return Map.of("message", "Promotion of " + from + " undone");
    }
}
