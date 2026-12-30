package com.school.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.school.model.Models.*;
import com.school.model.Repos;
import com.school.service.*;
import jakarta.validation.Valid;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.*;

/**
 * Siblings under one parent: see the combined dues of all children and take one payment for one, some or all of them.
 * Every child keeps their own receipt; the receipts of one payment share a pay group and print as one family receipt.
 */
@RestController
@RequestMapping("/api/school")
public class FamilyController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.school.service.YearService years;
    private final Tenant tenant;
    private final Repos.Families families;
    private final Repos.Students students;
    private final Repos.FeeReceipts receipts;
    private final Repos.Classes classes;
    private final FamilyService family;
    private final MoneyController money;
    private final CryptoService crypto;
    private final ObjectMapper json;

    public FamilyController(Tenant tenant, Repos.Families families, Repos.Students students, Repos.FeeReceipts receipts,
                            Repos.Classes classes, FamilyService family, MoneyController money, CryptoService crypto, ObjectMapper json) {
        this.tenant = tenant;
        this.families = families;
        this.students = students;
        this.receipts = receipts;
        this.classes = classes;
        this.family = family;
        this.money = money;
        this.crypto = crypto;
        this.json = json;
    }

    private Family one(Long id) {
        return families.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Family"));
    }

    private Student student(Long id) {
        return students.findByIdAndSchoolId(id, tenant.id()).orElseThrow(() -> ApiException.notFound("Student"));
    }

    private Map<String, String> details(Student s) {
        if (s.detailsEnc == null) return Map.of();
        try { return json.readValue(crypto.decrypt(s.detailsEnc), new TypeReference<Map<String, String>>() {}); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    private static String digits(String v) { return v == null ? "" : v.replaceAll("\\D", ""); }

    /** One child as shown inside a family: the ledger (with itemized dues) plus the class name. */
    private Map<String, Object> child(Student s, Map<Long, String> className, MoneyController.Bulk bulk) {
        s = years.view(s, years.selected());
        Map<String, Object> m = bulk == null ? money.ledger(s) : money.ledger(s, bulk);
        m.put("className", className.getOrDefault(s.classId, "-"));
        m.put("rollNo", s.rollNo);
        m.put("left", s.leftOn != null);
        m.put("email", s.email);
        return m;
    }

    private Map<Long, String> classNames() {
        Map<Long, String> out = new HashMap<>();
        classes.findBySchoolId(tenant.id()).forEach(c -> out.put(c.id, c.name + " - " + c.section));
        return out;
    }

    /** Family card: the children, each child's itemized dues, and the combined totals. */
    private Map<String, Object> view(Family f, Map<Long, String> className) { return view(f, className, null, null); }

    /** bulk / membersOf are preloaded by the list screen so it does not query once per family and per child (both null = load for this family only). */
    private Map<String, Object> view(Family f, Map<Long, String> className, MoneyController.Bulk bulk, Map<Long, List<Student>> membersOf) {
        List<Map<String, Object>> kids = new ArrayList<>();
        BigDecimal dues = BigDecimal.ZERO, paid = BigDecimal.ZERO, tuition = BigDecimal.ZERO, transport = BigDecimal.ZERO,
                hostel = BigDecimal.ZERO, other = BigDecimal.ZERO, monthly = BigDecimal.ZERO;
        List<Student> list = new ArrayList<>(membersOf == null ? family.members(tenant.id(), f.id) : membersOf.getOrDefault(f.id, List.of()));
        list.sort(Comparator.comparing((Student s) -> s.name == null ? "" : s.name.toLowerCase()));
        list.removeIf(s -> s.tcIssued);   // shown under TC Students only; the family link is kept for undo
        for (Student s : list) {
            Map<String, Object> c = child(s, className, bulk);
            kids.add(c);
            @SuppressWarnings("unchecked") Map<String, Object> it = (Map<String, Object>) c.get("itemized");
            dues = dues.add((BigDecimal) c.get("dues"));
            paid = paid.add((BigDecimal) c.get("totalPaid"));
            monthly = monthly.add((BigDecimal) c.get("monthlyFee"));
            tuition = tuition.add((BigDecimal) it.get("tuition"));
            transport = transport.add((BigDecimal) it.get("transport"));
            hostel = hostel.add((BigDecimal) it.get("hostel"));
            other = other.add((BigDecimal) it.get("other"));
        }
        Map<String, Object> total = new LinkedHashMap<>();
        total.put("tuition", Calc.money(tuition));
        total.put("transport", Calc.money(transport));
        total.put("hostel", Calc.money(hostel));
        total.put("other", Calc.money(other));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.id);
        m.put("name", f.name);
        m.put("children", kids);
        m.put("dues", Calc.money(dues));
        m.put("totalPaid", Calc.money(paid));
        m.put("monthlyFee", Calc.money(monthly));
        m.put("itemized", total);
        return m;
    }

    /** All families with their children and combined dues. */
    @GetMapping("/families")
    public List<Map<String, Object>> list() {
        Map<Long, String> names = classNames();
        List<Map<String, Object>> out = new ArrayList<>();
        MoneyController.Bulk bulk = money.bulk(tenant.id());
        Map<Long, List<Student>> membersOf = new HashMap<>();
        for (Student s : students.findBySchoolId(tenant.id()))
            if (s.familyId != null && !s.tcIssued) membersOf.computeIfAbsent(s.familyId, k -> new ArrayList<>()).add(s);
        for (Family f : families.findBySchoolId(tenant.id()))
            if (membersOf.containsKey(f.id)) out.add(view(f, names, bulk, membersOf));
        out.sort(Comparator.comparing((Map<String, Object> x) -> (BigDecimal) x.get("dues")).reversed());
        return out;
    }

    @GetMapping("/families/{id}")
    public Map<String, Object> get(@PathVariable Long id) { return view(one(id), classNames()); }

    /** The family of one student, or {"family": null} when the student is not linked. */
    @GetMapping("/students/{id}/family")
    public Map<String, Object> ofStudent(@PathVariable Long id) {
        Student s = student(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("family", s.familyId == null ? null : view(one(s.familyId), classNames()));
        return out;
    }

    /**
     * Other students who probably are brothers or sisters: same father's or mother's mobile number, or the same father's name
     * with the same mother's name. Only a hint: nothing is linked until the admin confirms.
     */
    @GetMapping("/students/{id}/sibling-suggestions")
    public List<Map<String, Object>> suggestions(@PathVariable Long id) {
        Student me = student(id);
        Map<String, String> d = details(me);
        Set<String> phones = new HashSet<>();
        for (String k : List.of("fatherMobile", "motherMobile", "fatherWhatsapp", "motherWhatsapp")) {
            String v = digits(d.get(k));
            if (v.length() == 10) phones.add(v);
        }
        String father = d.getOrDefault("fatherName", "").trim().toLowerCase(), mother = d.getOrDefault("motherName", "").trim().toLowerCase();
        Map<Long, String> names = classNames();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Student o : students.findBySchoolIdAndActiveTrue(tenant.id())) {
            if (o.tcIssued || o.id.equals(me.id) || (o.familyId != null && o.familyId.equals(me.familyId))) continue;
            Map<String, String> od = details(o);
            String why = null;
            for (String k : List.of("fatherMobile", "motherMobile", "fatherWhatsapp", "motherWhatsapp"))
                if (why == null && phones.contains(digits(od.get(k)))) why = "Same parent mobile number";
            if (why == null && !father.isEmpty() && !mother.isEmpty()
                    && father.equals(od.getOrDefault("fatherName", "").trim().toLowerCase())
                    && mother.equals(od.getOrDefault("motherName", "").trim().toLowerCase())) why = "Same father and mother name";
            if (why == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", o.id);
            m.put("name", o.name);
            m.put("admissionNo", o.admissionNo);
            m.put("className", names.getOrDefault(o.classId, "-"));
            m.put("reason", why);
            m.put("linkedElsewhere", o.familyId != null);
            out.add(m);
            if (out.size() >= 15) break;
        }
        return out;
    }

    private String defaultName(List<Student> list) {
        for (Student s : list) {
            String f = details(s).get("fatherName");
            if (f != null && !f.isBlank()) return f.trim();
        }
        return list.get(0).name + " family";
    }

    /** Links 2 or more students as brothers / sisters. */
    @PostMapping("/families")
    public Map<String, Object> create(@Valid @RequestBody Dto.FamilyIn in) {
        List<Student> list = family.byIds(tenant.id(), in.studentIds());
        String name = in.name() == null || in.name().isBlank() ? defaultName(list) : in.name().trim();
        Family f = family.create(tenant.id(), name, list);
        return view(f, classNames());
    }

    @PutMapping("/families/{id}")
    public Map<String, Object> rename(@PathVariable Long id, @Valid @RequestBody Dto.FamilyName in) {
        Family f = one(id);
        f.name = in.name().trim();
        families.save(f);
        return view(f, classNames());
    }

    @PostMapping("/families/{id}/students")
    public Map<String, Object> addChildren(@PathVariable Long id, @Valid @RequestBody Dto.FamilyStudents in) {
        Family f = one(id);
        family.add(f, family.byIds(tenant.id(), in.studentIds()));
        return view(f, classNames());
    }

    /** Takes one child out of the family. If fewer than two are left the family is removed (nobody loses any fee record). */
    @DeleteMapping("/families/{id}/students/{studentId}")
    public Map<String, String> removeChild(@PathVariable Long id, @PathVariable Long studentId) {
        one(id);
        Student s = student(studentId);
        if (!id.equals(s.familyId)) throw ApiException.bad(s.name + " is not in this family");
        family.unlink(s);
        return Map.of("message", s.name + " removed from the family");
    }

    @DeleteMapping("/families/{id}")
    public Map<String, String> dissolve(@PathVariable Long id) {
        one(id);
        family.dissolve(tenant.id(), id);
        return Map.of("message", "Family unlinked. Every child keeps their own fee records");
    }

    // ---- paying ----

    /**
     * Takes one payment for one, some or all children. A receipt is made for every child in the list (all or nothing: if one is refused,
     * none is saved). "Pay pending months" covers the child's unbilled months; if they are not one unbroken stretch, extra receipts with
     * no money are added for the other stretches so every month is marked as billed and the dues stay correct.
     */
    @PostMapping("/families/{id}/pay")
    @Transactional
    public Map<String, Object> pay(@PathVariable Long id, @Valid @RequestBody Dto.FamilyPay in) {
        one(id);
        Set<Long> seen = new HashSet<>();
        for (Dto.FamilyPayItem it : in.items())
            if (!seen.add(it.studentId())) throw ApiException.bad("A child is in the list twice");
        BigDecimal total = BigDecimal.ZERO;
        for (Dto.FamilyPayItem it : in.items()) total = total.add(it.paid());
        if (total.signum() <= 0) throw ApiException.bad("Enter the amount paid for at least one child");
        String group = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        List<FeeReceipt> made = new ArrayList<>();
        synchronized (money) {
            for (Dto.FamilyPayItem it : in.items()) {
                Student s = student(it.studentId());
                if (!id.equals(s.familyId)) throw ApiException.bad(s.name + " is not in this family");
                String reason = it.paymentReason() != null && !it.paymentReason().isBlank() ? it.paymentReason() : in.paymentReason();
                if (!it.coverPending()) {
                    made.add(money.createReceipt(s, feeIn(s, it, it.fromMonth(), it.toMonth(), it.paid(), it.extras(), it.discount(), reason, in), group));
                    continue;
                }
                @SuppressWarnings("unchecked") List<String> pending = (List<String>) money.ledger(s).get("pendingMonths");
                List<YearMonth[]> runs = Calc.runs(pending);
                if (runs.isEmpty()) {          // nothing unbilled: still record the money (old dues, extra heads)
                    made.add(money.createReceipt(s, feeIn(s, it, null, null, it.paid(), it.extras(), it.discount(), reason, in), group));
                    continue;
                }
                for (int i = 0; i < runs.size(); i++) {
                    boolean first = i == 0;
                    made.add(money.createReceipt(s, feeIn(s, it, runs.get(i)[0].toString(), runs.get(i)[1].toString(),
                            first ? it.paid() : BigDecimal.ZERO, first ? it.extras() : null, first ? it.discount() : null, reason, in), group));
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("payGroup", group);
        out.put("receiptIds", made.stream().map(r -> r.id).toList());
        out.put("firstReceiptId", made.get(0).id);
        out.put("totalPaid", Calc.money(total));
        out.put("message", "Received " + Calc.money(total) + " for " + in.items().size() + " child" + (in.items().size() > 1 ? "ren" : ""));
        return out;
    }

    private static Dto.FeeIn feeIn(Student s, Dto.FamilyPayItem it, String from, String to, BigDecimal paid, List<Dto.Extra> extras,
                                   BigDecimal discount, String reason, Dto.FamilyPay in) {
        return new Dto.FeeIn(s.id, from, to, extras, discount, paid, in.mode(), in.paidOn(), in.remark(), reason, null);
    }

    /** The receipts of one family payment (what the family receipt prints). */
    List<FeeReceipt> group(String payGroup) {
        List<FeeReceipt> list = receipts.findBySchoolIdAndPayGroupOrderByIdAsc(tenant.id(), payGroup);
        if (list.isEmpty()) throw ApiException.notFound("Family payment");
        return list;
    }
}
