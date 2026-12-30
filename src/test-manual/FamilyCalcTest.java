import com.school.service.Calc;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Run: see README ("itemized fees"). Checks the tuition / transport / hostel split. */
public class FamilyCalcTest {
    static int n;
    static void eq(Object a, Object b) { n++; if (!String.valueOf(a).equals(String.valueOf(b))) throw new AssertionError("#" + n + ": got " + a + " want " + b); }
    static BigDecimal d(String s) { return new BigDecimal(s); }
    static LocalDate l(String s) { return LocalDate.parse(s); }
    static BigDecimal sum(BigDecimal[] p) { return p[0].add(p[1]).add(p[2]); }

    public static void main(String[] x) {
        YearMonth nov = YearMonth.of(2026, 11);
        var per = List.of(new Calc.Period("TRANSPORT", l("2026-11-21"), null, d("900")),
                new Calc.Period("HOSTEL", l("2026-01-01"), l("2026-11-10"), d("600")));
        // tuition 3000 minus 10% = 2700, transport 10/30 of 900 = 300, hostel 10/30 of 600 = 200
        BigDecimal[] p = Calc.monthParts(d("3000"), d("10"), false, per, nov, l("2026-01-01"), null);
        eq(p[0], "2700.00"); eq(p[1], "300.00"); eq(p[2], "200.00");
        // the parts always add up to the month charge the dues use
        eq(sum(p), Calc.studentMonthCharge(d("3000"), d("10"), false, per, nov, l("2026-01-01"), null));
        // a full month without services: everything is tuition
        BigDecimal[] q = Calc.monthParts(d("1400"), null, false, List.of(), nov, l("2026-01-01"), null);
        eq(q[0], "1400.00"); eq(q[1], "0.00"); eq(q[2], "0.00");
        // free student: three zeros
        BigDecimal[] f = Calc.monthParts(d("3000"), null, true, per, nov, l("2026-01-01"), null);
        eq(sum(f), "0.00");
        // part month for tuition too: joined on the 21st
        BigDecimal[] j = Calc.monthParts(d("3000"), null, false, per, nov, l("2026-11-21"), null);
        eq(sum(j), Calc.studentMonthCharge(d("3000"), null, false, per, nov, l("2026-11-21"), null));
        // several months: parts of a range add up to the total of the range
        BigDecimal t = BigDecimal.ZERO, tr = BigDecimal.ZERO, h = BigDecimal.ZERO, all = BigDecimal.ZERO;
        for (YearMonth m : Calc.months(YearMonth.of(2026, 9), YearMonth.of(2026, 12))) {
            BigDecimal[] r = Calc.monthParts(d("3000"), d("10"), false, per, m, l("2026-01-01"), null);
            t = t.add(r[0]); tr = tr.add(r[1]); h = h.add(r[2]);
            all = all.add(Calc.studentMonthCharge(d("3000"), d("10"), false, per, m, l("2026-01-01"), null));
        }
        eq(t.add(tr).add(h), all);
        // automatic amount: split unchanged
        BigDecimal[] same = Calc.splitAmount(d("3200"), p);
        eq(same[0], "2700.00"); eq(same[1], "300.00"); eq(same[2], "200.00");
        // admin typed 3000 instead of 3200: transport and hostel keep their share (300/3200, 200/3200), tuition takes the rest
        BigDecimal[] o = Calc.splitAmount(d("3000"), p);
        eq(o[1], "281.25"); eq(o[2], "187.50"); eq(o[0], "2531.25"); eq(sum(o), "3000.00");
        // nothing automatic (months charged 0) but an amount typed: all tuition
        BigDecimal[] z = Calc.splitAmount(d("500"), Calc.monthParts(d("0"), null, false, List.of(), nov, l("2026-01-01"), null));
        eq(z[0], "500.00"); eq(sum(z), "500.00");
        // split always adds up, for awkward numbers too
        BigDecimal[] w = Calc.splitAmount(d("1000.01"), new BigDecimal[]{d("333.33"), d("333.33"), d("333.34")});
        eq(sum(w), "1000.01");
        // unpaid months -> unbroken stretches (one receipt can only cover one stretch)
        var r1 = Calc.runs(List.of("2026-04", "2026-05", "2026-07", "2026-08", "2026-09", "2026-12"));
        eq(r1.size(), 3); eq(r1.get(0)[0] + ".." + r1.get(0)[1], "2026-04..2026-05");
        eq(r1.get(1)[0] + ".." + r1.get(1)[1], "2026-07..2026-09"); eq(r1.get(2)[0] + ".." + r1.get(2)[1], "2026-12..2026-12");
        eq(Calc.runs(List.of()).size(), 0);
        eq(Calc.runs(List.of("2026-12", "2027-01")).size(), 1);   // across a year end
        System.out.println("FamilyCalcTest: " + n + " checks passed");
    }
}
