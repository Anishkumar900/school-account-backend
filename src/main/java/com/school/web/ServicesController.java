package com.school.web;

import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.ApiException;
import com.school.service.Calc;
import com.school.service.ServiceBilling;
import jakarta.validation.Valid;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.*;

/**
 * A student's transport and hostel: add, remove and rejoin at any time, with dates.
 * Every change answers with the new state and the recalculated fees, so the screen updates at once.
 * Months that already have a receipt keep their receipt amounts; every month not yet billed follows the new dates.
 */
@RestController
@RequestMapping("/api/school/students/{id}/services")
public class ServicesController {
    private final Tenant tenant;
    private final Repos.Students students;
    private final Repos.TransportPoints points;
    private final ServiceBilling billing;
    private final MoneyController money;

    public ServicesController(Tenant tenant, Repos.Students students, Repos.TransportPoints points, ServiceBilling billing, MoneyController money) {
        this.tenant = tenant;
        this.students = students;
        this.points = points;
        this.billing = billing;
        this.money = money;
    }

    private Student student(Long id) {
        return students.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Student"));
    }

    private Map<String, Object> view(StudentService p, Map<Long, String> names) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id);
        m.put("kind", p.kind);
        m.put("pointId", p.pointId);
        m.put("pointName", p.pointId == null ? null : names.get(p.pointId));
        m.put("fee", Calc.money(p.fee));
        m.put("start", p.startDate);
        m.put("end", p.endDate);
        return m;
    }

    /** Where the student stands for one service: on it now, or never / no longer, with the last period for a quick rejoin. */
    private Map<String, Object> summary(List<StudentService> list, String kind, Map<Long, String> names) {
        StudentService open = ServiceBilling.open(list, kind);
        StudentService last = list.stream().filter(p -> p.kind.equals(kind)).reduce((a, b) -> b).orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("active", open != null);
        m.put("current", open == null ? null : view(open, names));
        m.put("last", last == null ? null : view(last, names));
        return m;
    }

    Map<String, Object> state(Student s) {
        Map<Long, String> names = new HashMap<>();
        points.findBySchoolId(tenant.id()).forEach(p -> names.put(p.id, p.name));
        List<StudentService> list = billing.of(s.id);
        Map<String, Object> led = money.ledger(s);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("studentId", s.id);
        m.put("admissionDate", s.admissionDate);
        m.put("leftOn", s.leftOn);
        m.put("freeStudent", s.freeStudent);
        m.put("tuitionNet", Calc.monthlyFee(s.tuitionFee, null, null, s.discountPercent, s.freeStudent));
        m.put("monthlyFee", led.get("monthlyFee"));
        m.put("dues", led.get("dues"));
        m.put("pendingMonths", led.get("pendingMonths"));
        m.put("pendingBreakdown", led.get("pendingBreakdown"));
        m.put("transport", summary(list, ServiceBilling.TRANSPORT, names));
        m.put("hostel", summary(list, ServiceBilling.HOSTEL, names));
        m.put("periods", list.stream().map(p -> view(p, names)).toList());
        return m;
    }

    @GetMapping
    public Map<String, Object> get(@PathVariable Long id) { return state(student(id)); }

    private Map<String, Object> answer(Student s, Map<String, Object> before, String what) {
        Map<String, Object> after = state(s);
        BigDecimal f0 = (BigDecimal) before.get("monthlyFee"), f1 = (BigDecimal) after.get("monthlyFee");
        BigDecimal d0 = (BigDecimal) before.get("dues"), d1 = (BigDecimal) after.get("dues");
        StringBuilder msg = new StringBuilder(what + ". Monthly fee " + f0 + " -> " + f1);
        if (d0.compareTo(d1) != 0) msg.append(", dues ").append(d0).append(" -> ").append(d1);
        after.put("message", msg.toString());
        return after;
    }

    /** Add (or rejoin) transport with pointId, or hostel with fee, from a date. */
    @PostMapping("/{kind}/join")
    @Transactional
    public Map<String, Object> join(@PathVariable Long id, @PathVariable String kind, @Valid @RequestBody Dto.ServiceJoin in) {
        Student s = student(id);
        String k = ServiceBilling.kindOf(kind);
        Map<String, Object> before = state(s);
        Long pointId = null;
        BigDecimal fee = in.fee();
        if (k.equals(ServiceBilling.TRANSPORT)) {
            if (in.pointId() == null) throw ApiException.bad("Choose a pickup point");
            TransportPoint p = points.findByIdAndSchoolId(in.pointId(), tenant.id()).orElseThrow(() -> ApiException.bad("That pickup point does not exist"));
            if (!p.active) throw ApiException.bad("This pickup point is switched off");
            pointId = p.id;
            fee = p.fee;
        }
        billing.join(s, k, pointId, fee, in.from());
        return answer(s, before, (k.equals(ServiceBilling.TRANSPORT) ? "Transport" : "Hostel") + " added from " + in.from());
    }

    /** Remove: the last day of service is the date given. */
    @PostMapping("/{kind}/leave")
    @Transactional
    public Map<String, Object> leave(@PathVariable Long id, @PathVariable String kind, @Valid @RequestBody Dto.ServiceLeave in) {
        Student s = student(id);
        String k = ServiceBilling.kindOf(kind);
        Map<String, Object> before = state(s);
        billing.leave(s, k, in.on());
        return answer(s, before, (k.equals(ServiceBilling.TRANSPORT) ? "Transport" : "Hostel") + " removed after " + in.on());
    }

    /** Delete a wrongly entered period completely. */
    @DeleteMapping("/periods/{periodId}")
    @Transactional
    public Map<String, Object> delete(@PathVariable Long id, @PathVariable Long periodId) {
        Student s = student(id);
        Map<String, Object> before = state(s);
        billing.deletePeriod(s, periodId);
        return answer(s, before, "Entry deleted");
    }
}
