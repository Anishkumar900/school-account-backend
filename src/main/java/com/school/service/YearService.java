package com.school.service;

import com.school.model.Models.*;
import com.school.model.Repos;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.*;

/**
 * Sessions run April to March. The screen may send X-Session to look at one session; without it the latest data is shown.
 * A session is "closed" for a school once its students were promoted out of it.
 */
@Service
public class YearService {
    public static final String PASSED_OUT = "Passed out";
    private final Repos.Histories histories;

    public YearService(Repos.Histories histories) { this.histories = histories; }

    public static String of(LocalDate d) {
        int y = d.getMonthValue() >= 4 ? d.getYear() : d.getYear() - 1;
        return y + "-" + (y + 1);
    }
    public static String of(YearMonth m) { return of(m.atDay(1)); }
    public static LocalDate start(String s) { return LocalDate.of(Integer.parseInt(s.substring(0, 4)), 4, 1); }
    public static LocalDate end(String s) { return start(s).plusYears(1).minusDays(1); }
    public static String current() { return of(LocalDate.now(ZoneId.of("Asia/Kolkata"))); }
    public static boolean valid(String s) {
        return s != null && s.matches("^\\d{4}-\\d{4}$") && Integer.parseInt(s.substring(5)) == Integer.parseInt(s.substring(0, 4)) + 1;
    }

    private static HttpServletRequest request() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a ? a.getRequest() : null;
    }

    /** The session chosen on screen, or null for "latest". */
    public String selected() {
        HttpServletRequest r = request();
        String s = r == null ? null : r.getHeader("X-Session");
        return valid(s) ? s : null;
    }

    /** History of one student, oldest session first. Remembered for the length of the request. */
    @SuppressWarnings("unchecked")
    private Map<Long, TreeMap<String, StudentHistory>> all(Long schoolId) {
        HttpServletRequest r = request();
        String key = "history-" + schoolId;
        Object cached = r == null ? null : r.getAttribute(key);
        if (cached != null) return (Map<Long, TreeMap<String, StudentHistory>>) cached;
        Map<Long, TreeMap<String, StudentHistory>> out = new HashMap<>();
        for (StudentHistory h : histories.findBySchoolId(schoolId))
            out.computeIfAbsent(h.studentId, k -> new TreeMap<>()).put(h.session, h);
        if (r != null) r.setAttribute(key, out);
        return out;
    }

    public boolean closed(Long schoolId, String session) {
        return session != null && all(schoolId).values().stream().anyMatch(m -> m.ceilingKey(session) != null);
    }

    /** Old session: shown as it was, and nothing can be changed. */
    public boolean past(Long schoolId) {
        String s = selected();
        return s != null && (s.compareTo(current()) < 0 || closed(schoolId, s));
    }

    private Map.Entry<String, StudentHistory> row(Student s, String session) {
        TreeMap<String, StudentHistory> m = all(s.schoolId).get(s.id);
        return m == null ? null : m.ceilingEntry(session);
    }

    /** The student as they were in that session (a copy). With no session, the student as saved now. */
    public Student view(Student s, String session) {
        if (session == null) return s;
        var e = row(s, session);
        // nothing recorded and the session is not over: the saved record is the truth
        if (e == null && session.compareTo(current()) >= 0) return s;
        Student c = s.copy();
        if (e != null) {
            StudentHistory h = e.getValue();
            c.classId = h.classId;
            c.rollNo = h.rollNo;
            c.tuitionFee = h.tuitionFee;
            c.transportFee = h.transportFee;
            c.hostelFee = h.hostelFee;
            c.transportPointId = h.transportPointId;
            c.discountPercent = h.discountPercent;
            c.freeStudent = h.freeStudent;
            boolean leftThatYear = s.leftOn != null && !s.leftOn.isAfter(end(e.getKey()));
            c.leftOn = leftThatYear ? s.leftOn : h.leftOn;
            c.leaveReason = leftThatYear ? s.leaveReason : h.leaveReason;
        }
        c.session = session;
        return c;
    }

    private boolean enrolled(Student s, String session) {
        if (s.admissionDate != null && s.admissionDate.isAfter(end(session))) return false;
        if (row(s, session) == null && valid(s.session) && s.session.compareTo(session) > 0) return false;
        Student v = view(s, session);
        return v.leftOn == null || !v.leftOn.isBefore(start(session));
    }

    /**
     * The students of a list for the chosen session (or for `session` when given).
     * byClass = a class-wise list, where passed-out students must not mix with the new batch.
     */
    public List<Student> list(List<Student> students, String session, boolean byClass) {
        students = students.stream().filter(x -> !x.tcIssued).toList();   // TC students have their own section
        if (session == null) session = selected();
        String s = session;
        if (s == null) return byClass ? students.stream().filter(x -> !PASSED_OUT.equals(x.leaveReason)).toList() : students;
        return students.stream().filter(x -> enrolled(x, s)).map(x -> view(x, s)).toList();
    }
}
