package com.school.service;

import com.school.model.Models.*;
import com.school.model.Repos;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Transport and hostel as dated periods. A student can join, leave and rejoin either one; the monthly bill follows the days.
 * Student.transportFee / hostelFee / transportPointId always describe the period that is open now, so older code keeps working.
 */
@Service
public class ServiceBilling {
    public static final String TRANSPORT = "TRANSPORT", HOSTEL = "HOSTEL";

    private final Repos.StudentServices periods;
    private final Repos.Students students;

    public ServiceBilling(Repos.StudentServices periods, Repos.Students students) {
        this.periods = periods;
        this.students = students;
    }

    public List<StudentService> of(Long studentId) { return periods.findByStudentIdOrderByStartDateAsc(studentId); }

    /** Every student's periods of a whole school in ONE query (same order as of()), for screens that list many students. */
    public java.util.Map<Long, List<Calc.Period>> calcPeriodsBySchool(Long schoolId) {
        java.util.Map<Long, List<Calc.Period>> out = new java.util.HashMap<>();
        periods.findBySchoolId(schoolId).stream()
                .sorted(java.util.Comparator.comparing((StudentService p) -> p.startDate, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .forEach(p -> out.computeIfAbsent(p.studentId, k -> new java.util.ArrayList<>()).add(new Calc.Period(p.kind, p.startDate, p.endDate, p.fee)));
        return out;
    }

    public List<Calc.Period> calcPeriods(Long studentId) {
        return of(studentId).stream().map(p -> new Calc.Period(p.kind, p.startDate, p.endDate, p.fee)).toList();
    }

    public static StudentService open(List<StudentService> list, String kind) {
        return list.stream().filter(p -> p.kind.equals(kind) && p.endDate == null).findFirst().orElse(null);
    }

    public static String kindOf(String path) {
        return switch (path == null ? "" : path.toLowerCase()) {
            case "transport" -> TRANSPORT;
            case "hostel" -> HOSTEL;
            default -> throw ApiException.bad("Service must be transport or hostel");
        };
    }

    /** Copies the open periods onto the student's current-fee fields. */
    public void refresh(Student s) {
        List<StudentService> list = of(s.id);
        StudentService t = open(list, TRANSPORT), h = open(list, HOSTEL);
        s.transportFee = t == null ? BigDecimal.ZERO : t.fee;
        s.transportPointId = t == null ? null : t.pointId;
        s.hostelFee = h == null ? BigDecimal.ZERO : h.fee;
        students.save(s);
    }

    private static void checkDate(Student s, LocalDate d, String what) {
        if (d == null) throw ApiException.bad(what + " date is required");
        if (d.isAfter(LocalDate.now())) throw ApiException.bad(what + " date cannot be in the future");
        if (s.admissionDate != null && d.isBefore(s.admissionDate)) throw ApiException.bad(what + " date is before the admission date (" + s.admissionDate + ")");
    }

    /** Starts a new period. Refused while one is open, or when it would overlap an earlier one. */
    public StudentService join(Student s, String kind, Long pointId, BigDecimal fee, LocalDate from) {
        checkDate(s, from, "Joining");
        if (fee == null || fee.signum() <= 0) throw ApiException.bad("The monthly fee must be more than 0");
        List<StudentService> list = of(s.id);
        if (open(list, kind) != null)
            throw ApiException.conflict("This student is already on " + kind.toLowerCase() + ". Remove it first");
        for (StudentService p : list)
            if (p.kind.equals(kind) && p.endDate != null && !from.isAfter(p.endDate))
                throw ApiException.bad("An earlier " + kind.toLowerCase() + " period lasts until " + p.endDate + ". Choose a date after it");
        StudentService n = new StudentService();
        n.schoolId = s.schoolId;
        n.studentId = s.id;
        n.kind = kind;
        n.pointId = pointId;
        n.fee = Calc.money(fee);
        n.startDate = from;
        periods.save(n);
        refresh(s);
        return n;
    }

    /** Ends the open period; the last day of service is {@code on}. */
    public void leave(Student s, String kind, LocalDate on) {
        checkDate(s, on, "Leaving");
        StudentService o = open(of(s.id), kind);
        if (o == null) throw ApiException.bad("This student is not on " + kind.toLowerCase() + " right now");
        if (on.isBefore(o.startDate)) throw ApiException.bad("Leaving date is before the joining date (" + o.startDate + ")");
        o.endDate = on;
        periods.save(o);
        refresh(s);
    }

    /** Removes one period completely (a wrong entry), as if it never happened. */
    public void deletePeriod(Student s, Long periodId) {
        StudentService p = periods.findByIdAndSchoolId(periodId, s.schoolId).orElseThrow(() -> ApiException.notFound("Period"));
        if (!p.studentId.equals(s.id)) throw ApiException.notFound("Period");
        periods.delete(p);
        refresh(s);
    }

    public void deleteAllOf(Long studentId) { periods.deleteAll(of(studentId)); }

    /** A pickup point's fee changed: every open period on it follows (months not yet billed change, as before). */
    public void pointFeeChanged(Long schoolId, Long pointId, BigDecimal fee) {
        for (StudentService p : periods.findBySchoolIdAndPointIdAndEndDateIsNull(schoolId, pointId)) {
            p.fee = Calc.money(fee);
            periods.save(p);
        }
    }

    /**
     * Brings the periods in line with the fee fields already set on the student (the edit form, a CSV import, the old pickup
     * point picker). {@code effective} is the day a new or changed service takes effect.
     * New fee -> a period opens. Different pickup point -> the old period ends the day before and a new one starts.
     * Same point, different fee -> the open period is corrected in place. Fee 0 -> the open period ends the day before.
     */
    public void sync(Student s, LocalDate effective) {
        List<StudentService> list = of(s.id);
        syncKind(s, list, TRANSPORT, Calc.nz(s.transportFee), s.transportPointId, effective);
        syncKind(s, list, HOSTEL, Calc.nz(s.hostelFee), null, effective);
    }

    private void syncKind(Student s, List<StudentService> list, String kind, BigDecimal fee, Long pointId, LocalDate effective) {
        StudentService o = open(list, kind);
        LocalDate day = effective == null ? LocalDate.now() : effective;
        if (s.admissionDate != null && day.isBefore(s.admissionDate)) day = s.admissionDate;
        if (fee.signum() <= 0) {
            if (o == null) return;
            if (!o.startDate.isBefore(day)) periods.delete(o);            // started today or later: it never happened
            else { o.endDate = day.minusDays(1); periods.save(o); }
            return;
        }
        if (o == null) {
            LocalDate start = day;
            for (StudentService p : list)
                if (p.kind.equals(kind) && p.endDate != null && !start.isAfter(p.endDate)) start = p.endDate.plusDays(1);
            StudentService n = new StudentService();
            n.schoolId = s.schoolId; n.studentId = s.id; n.kind = kind; n.pointId = pointId; n.fee = Calc.money(fee); n.startDate = start;
            periods.save(n);
            return;
        }
        boolean pointChanged = kind.equals(TRANSPORT) && !java.util.Objects.equals(o.pointId, pointId);
        if (pointChanged && o.startDate.isBefore(day)) {
            o.endDate = day.minusDays(1);
            periods.save(o);
            StudentService n = new StudentService();
            n.schoolId = s.schoolId; n.studentId = s.id; n.kind = kind; n.pointId = pointId; n.fee = Calc.money(fee); n.startDate = day;
            periods.save(n);
        } else if (pointChanged || Calc.money(o.fee).compareTo(Calc.money(fee)) != 0) {
            o.pointId = pointId;
            o.fee = Calc.money(fee);
            periods.save(o);
        }
    }

    /** The old one-step pickup point picker: a point (or null = none) taking effect on {@code effective}. */
    public void setTransport(Student s, TransportPoint p, LocalDate effective) {
        s.transportPointId = p == null ? null : p.id;
        s.transportFee = p == null ? BigDecimal.ZERO : p.fee;
        students.save(s);
        sync(s, effective);
    }
}
