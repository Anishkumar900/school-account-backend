import com.school.service.Calc;
import java.math.BigDecimal;
import java.time.*;
public class CalcTest {
    static int n;
    static void eq(Object a, Object b) { n++; if (!String.valueOf(a).equals(String.valueOf(b))) throw new AssertionError("#" + n + ": got " + a + " want " + b); }
    static BigDecimal d(String s) { return new BigDecimal(s); }
    static LocalDate l(String s) { return LocalDate.parse(s); }
    public static void main(String[] x) {
        eq(Calc.monthlyFee(d("1400"), d("1100"), null, null, false), "2500.00");
        eq(Calc.monthlyFee(d("1400"), d("1100"), null, d("10"), false), "2360.00");
        eq(Calc.monthlyFee(d("1400"), d("1100"), null, null, true), "0.00");
        eq(Calc.months(YearMonth.of(2026,11), YearMonth.of(2027,2)).size(), 4);
        eq(Calc.cyclesStarted(l("2026-01-15"), 1, l("2026-01-14")), 0);
        eq(Calc.cyclesStarted(l("2026-01-15"), 1, l("2026-01-15")), 1);
        eq(Calc.cyclesStarted(l("2026-01-15"), 1, l("2026-02-14")), 1);
        eq(Calc.cyclesStarted(l("2026-01-15"), 1, l("2026-02-15")), 2);
        eq(Calc.cyclesStarted(l("2026-01-31"), 1, l("2026-02-28")), 2);
        eq(Calc.cyclesStarted(l("2026-01-01"), 12, l("2026-12-31")), 1);
        eq(Calc.cyclesStarted(l("2026-01-01"), 12, l("2027-01-01")), 2);
        eq(Calc.nextDue(l("2026-01-01"), 3, l("2026-05-10")), "2026-07-01");
        eq(Calc.paidUntil(l("2026-01-01"), 1, d("500"), BigDecimal.ZERO, d("1000")), "2026-03-01");
        eq(Calc.paidUntil(l("2026-01-01"), 1, d("500"), BigDecimal.ZERO, d("999")), "2026-02-01");
        eq(Calc.paidUntil(l("2026-01-01"), 12, d("6000"), d("500"), d("500")), "2026-01-01");
        eq(Calc.paidUntil(l("2026-01-01"), 3, d("1500"), null, d("1500")), "2026-04-01");
        eq(Calc.paidUntil(l("2026-01-01"), 3, d("0"), null, null), "null");
        eq(Calc.netSalary(d("30000"), d("2000"), d("500"), 30, 2), "29500.00");
        eq(Calc.grade(Calc.percent(45, 50)), "A+");
        eq(Calc.grade(32.99), "F");
        // salary due: month 1 net 20000, only 10000 paid -> 10000 due; month 2 net 20000, 30000 paid -> nothing due
        eq(Calc.dueAfter(BigDecimal.ZERO, d("20000"), d("10000")), "10000.00");
        eq(Calc.dueAfter(d("10000"), d("20000"), d("30000")), "0.00");
        eq(Calc.dueAfter(d("10000"), d("20000"), d("20000")), "10000.00");   // paid only this month: old due stays
        eq(Calc.dueAfter(BigDecimal.ZERO, d("20000"), d("25000")), "-5000.00");   // advance
        eq(Calc.paidOrNet(null, d("20000")), "20000");                          // old slips were paid in full
        eq(Calc.paidOrNet(d("0"), d("20000")), "0");
        System.out.println("All " + n + " calculation checks passed");
    }
}
