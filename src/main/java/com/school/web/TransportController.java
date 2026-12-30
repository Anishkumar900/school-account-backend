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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Transport pickup points. The admin can create as many as needed, each with its own monthly fee.
 * A student who picks one gets its fee added to the monthly bill; removing it takes the fee off again.
 * Receipts already made keep their own amounts, so only months not yet billed are affected.
 */
@RestController
@RequestMapping("/api/school")
public class TransportController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    private final Tenant tenant;
    private final Repos.TransportPoints points;
    private final Repos.Students students;
    private final ServiceBilling billing;

    public TransportController(Tenant tenant, Repos.TransportPoints points, Repos.Students students, ServiceBilling billing) {
        this.billing = billing;
        this.tenant = tenant;
        this.points = points;
        this.students = students;
    }

    private TransportPoint point(Long id) {
        return points.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Pickup point"));
    }

    @GetMapping("/transport-points")
    public List<Map<String, Object>> list() {
        Long sid = tenant.id();
        Map<Long, Long> count = new HashMap<>();
        for (Student s : years.list(students.findBySchoolIdAndActiveTrue(sid), null, false))
            if (s.transportPointId != null) count.merge(s.transportPointId, 1L, Long::sum);
        List<Map<String, Object>> out = new ArrayList<>();
        for (TransportPoint p : points.findBySchoolIdOrderByNameAsc(sid)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.id);
            m.put("name", p.name);
            m.put("fee", Calc.money(p.fee));
            m.put("active", p.active);
            m.put("students", count.getOrDefault(p.id, 0L));
            out.add(m);
        }
        return out;
    }

    private TransportPoint save(TransportPoint p, Dto.TransportPointIn in) {
        String name = in.name().trim();
        points.findBySchoolId(tenant.id()).stream()
                .filter(x -> !x.id.equals(p.id) && x.name.equalsIgnoreCase(name)).findAny()
                .ifPresent(x -> { throw ApiException.conflict("A pickup point named \"" + name + "\" already exists"); });
        p.schoolId = tenant.id();
        p.name = name;
        p.fee = Calc.money(in.fee());
        if (in.active() != null) p.active = in.active();
        return points.save(p);
    }

    @PostMapping("/transport-points")
    public TransportPoint add(@Valid @RequestBody Dto.TransportPointIn in) { return save(new TransportPoint(), in); }

    /** Changing the fee changes the monthly bill of every student on this point, from the months not yet billed. */
    @PutMapping("/transport-points/{id}")
    @Transactional
    public TransportPoint edit(@PathVariable Long id, @Valid @RequestBody Dto.TransportPointIn in) {
        TransportPoint p = save(point(id), in);
        for (Student s : students.findBySchoolIdAndTransportPointId(tenant.id(), id)) {
            s.transportFee = p.fee;
            students.save(s);
        }
        billing.pointFeeChanged(tenant.id(), id, p.fee);
        return p;
    }

    @DeleteMapping("/transport-points/{id}")
    public Map<String, String> delete(@PathVariable Long id) {
        TransportPoint p = point(id);
        long used = students.findBySchoolIdAndTransportPointId(tenant.id(), id).size();
        if (used > 0) throw ApiException.conflict(used + " student(s), including any TC students, use this pickup point. Remove them from it first, or switch it off instead");
        points.delete(p);
        return Map.of("message", "Pickup point deleted");
    }

    /** Students on one pickup point. */
    @GetMapping("/transport-points/{id}/students")
    public List<Map<String, Object>> onPoint(@PathVariable Long id) {
        point(id);
        return students.findBySchoolIdAndTransportPointId(tenant.id(), id).stream().filter(s -> s.active && !s.tcIssued)
                .map(s -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", s.id);
                    m.put("name", s.name);
                    m.put("admissionNo", s.admissionNo);
                    m.put("classId", s.classId);
                    return m;
                }).toList();
    }

    /** Choose a pickup point for a student, or remove it (pointId empty) at any time. */
    @PutMapping("/students/{id}/transport")
    public Map<String, Object> choose(@PathVariable Long id, @RequestBody Dto.TransportChoice in) {
        Student s = students.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Student"));
        if (in.pointId() == null) {
            billing.setTransport(s, null, java.time.LocalDate.now());
        } else {
            TransportPoint p = point(in.pointId());
            if (!p.active) throw ApiException.bad("This pickup point is switched off");
            billing.setTransport(s, p, java.time.LocalDate.now());
        }
        return Map.of("transportPointId", s.transportPointId == null ? "" : s.transportPointId,
                "transportFee", Calc.money(s.transportFee),
                "monthlyFee", Calc.monthlyFee(s.tuitionFee, s.transportFee, s.hostelFee, s.discountPercent, s.freeStudent),
                "message", in.pointId() == null ? "Transport removed from the monthly bill" : "Transport added to the monthly bill");
    }

    // ---- CSV import ----

    /** "REWASI - 1100" -> name REWASI, fee 1100. The last " - number" is the fee. */
    private static final Pattern NAME_FEE = Pattern.compile("^(.*?)\\s*[-\u2013\u2014]\\s*\u20B9?\\s*(\\d[\\d,]*(?:\\.\\d+)?)\\s*$");
    private static final Set<String> NO_TRANSPORT = Set.of("none", "no", "no transport", "nil", "remove", "-");

    private static String cell(Map<String, String> row, String key) {
        String v = row.get(key);
        return v == null || v.isBlank() ? null : v.trim().replaceAll("\\s+", " ");
    }

    private static String key(String s) { return s.trim().replaceAll("\\s+", " ").toLowerCase(); }

    private static BigDecimal fee(String s) {
        try {
            BigDecimal v = new BigDecimal(s.replace(",", "").replace("\u20B9", "").trim());
            if (v.signum() < 0) throw new NumberFormatException();
            return v;
        } catch (NumberFormatException e) { throw ApiException.bad("Fee \"" + s + "\" is not a number"); }
    }

    /**
     * Gives many students a pickup point from a CSV. Students are found by admission no. A pickup point that exists is used as it is
     * (its own fee wins, a different fee in the file is only mentioned as a warning). A missing one is created when createPoints is on.
     * An empty Pickup point cell leaves the student alone; "None" removes transport.
     */
    @PostMapping("/transport-points/import")
    public Map<String, Object> importRows(@Valid @RequestBody Dto.TransportImport in) {
        Long sid = tenant.id();
        boolean dry = Boolean.TRUE.equals(in.dryRun());
        boolean create = in.createPoints() == null || in.createPoints();

        Map<String, Student> active = new HashMap<>();
        Set<String> left = new HashSet<>();
        for (Student s : students.findBySchoolId(sid)) {
            if (s.active && !s.tcIssued) active.put(key(s.admissionNo), s); else left.add(key(s.admissionNo));
        }
        Map<String, TransportPoint> known = new HashMap<>();
        for (TransportPoint p : points.findBySchoolIdOrderByNameAsc(sid)) known.put(key(p.name), p);
        Set<String> willCreate = new LinkedHashSet<>();   // names of points a dry run would create
        Set<String> seen = new HashSet<>();

        int assigned = 0, removed = 0, unchanged = 0, skipped = 0, created = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        List<Map<String, Object>> warnings = new ArrayList<>();
        int index = 0;
        for (Map<String, String> row : in.rows()) {
            index++;
            String line = cell(row, "_line") != null ? cell(row, "_line") : String.valueOf(index + 1);
            String adm = cell(row, "admissionNo");
            String shownName = cell(row, "name");
            try {
                if (adm == null) throw ApiException.bad("Admission no is empty");
                Student s = active.get(key(adm));
                if (s == null) throw ApiException.bad(left.contains(key(adm))
                        ? "Admission no " + adm + " belongs to a student who has left" : "No student with admission no " + adm);
                if (!seen.add(key(adm))) throw ApiException.bad("Admission no " + adm + " is in the file more than once");
                if (shownName == null) shownName = s.name;
                else if (!key(shownName).equals(key(s.name)))
                    warnings.add(Map.of("row", line, "admissionNo", adm, "name", s.name,
                            "message", "The file says \"" + shownName + "\" but the student is \"" + s.name + "\". Check the admission no"));

                String raw = cell(row, "pickupPoint");
                if (raw == null) { skipped++; continue; }          // nothing to do for this student

                if (NO_TRANSPORT.contains(key(raw))) {
                    if (s.transportPointId == null && (s.transportFee == null || s.transportFee.signum() == 0)) { unchanged++; continue; }
                    if (!dry) billing.setTransport(s, null, java.time.LocalDate.now());
                    removed++;
                    continue;
                }

                String name = raw;
                String feeText = cell(row, "fee");
                BigDecimal fileFee = feeText == null ? null : fee(feeText);
                Matcher m = NAME_FEE.matcher(raw);
                if (m.matches() && !m.group(1).isBlank()) {          // "NAME - 600"
                    name = m.group(1).trim();
                    if (fileFee == null) fileFee = fee(m.group(2));
                }
                if (name.length() > 100) throw ApiException.bad("Pickup point name is longer than 100 letters");

                TransportPoint p = known.get(key(name));
                if (p == null) {
                    if (!create) throw ApiException.bad("Pickup point \"" + name + "\" does not exist. Create it first or tick \"Create missing pickup points\"");
                    if (fileFee == null) throw ApiException.bad("Pickup point \"" + name + "\" is new, so the file needs its fee (\"" + name + " - 600\" or a Fee column)");
                    if (dry) {
                        willCreate.add(name);
                        p = new TransportPoint();                      // stand-in so the rest of the row can be checked
                        p.name = name; p.fee = Calc.money(fileFee); p.active = true;
                        known.put(key(name), p);
                    } else {
                        p = new TransportPoint();
                        p.schoolId = sid; p.name = name; p.fee = Calc.money(fileFee); p.active = true;
                        p = points.save(p);
                        known.put(key(name), p);
                        created++;
                    }
                } else if (fileFee != null && Calc.money(fileFee).compareTo(Calc.money(p.fee)) != 0 && !willCreate.contains(p.name)) {
                    warnings.add(Map.of("row", line, "admissionNo", adm, "name", s.name,
                            "message", "\"" + p.name + "\" costs " + Calc.money(p.fee) + " in the system but " + Calc.money(fileFee)
                                    + " in the file. The system fee is used. Change it on the Transport page if the file is right"));
                }
                if (!p.active) throw ApiException.bad("Pickup point \"" + p.name + "\" is switched off");

                if (p.id != null && p.id.equals(s.transportPointId) && Calc.money(s.transportFee).compareTo(Calc.money(p.fee)) == 0) { unchanged++; continue; }
                if (!dry) billing.setTransport(s, p, java.time.LocalDate.now());
                assigned++;
            } catch (ApiException e) {
                if (errors.size() < 200) errors.add(Map.of("row", line, "admissionNo", String.valueOf(adm), "name", String.valueOf(shownName), "message", e.getMessage()));
            } catch (Exception e) {
                if (errors.size() < 200) errors.add(Map.of("row", line, "admissionNo", String.valueOf(adm), "name", String.valueOf(shownName), "message", "Could not save this row"));
            }
        }
        int failed = in.rows().size() - assigned - removed - unchanged - skipped;
        int newPoints = dry ? willCreate.size() : created;
        StringBuilder msg = new StringBuilder(dry ? "Ready: " : "Done: ").append(assigned).append(" student(s) get a pickup point");
        if (removed > 0) msg.append(", ").append(removed).append(" lose transport");
        if (newPoints > 0) msg.append(", ").append(newPoints).append(" new pickup point(s) ").append(dry ? "will be created" : "created");
        if (unchanged > 0) msg.append(", ").append(unchanged).append(" already correct");
        if (skipped > 0) msg.append(", ").append(skipped).append(" had no pickup point in the file");
        if (failed > 0) msg.append(", ").append(failed).append(" ").append(dry ? "have a problem" : "skipped");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dryRun", dry); out.put("assigned", assigned); out.put("removed", removed); out.put("unchanged", unchanged);
        out.put("skipped", skipped); out.put("failed", failed); out.put("newPoints", newPoints); out.put("total", in.rows().size());
        out.put("errors", errors); out.put("warnings", warnings.size() > 200 ? warnings.subList(0, 200) : warnings);
        out.put("message", msg.toString());
        return out;
    }
}
