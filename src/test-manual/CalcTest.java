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
        // pro-rata: 10 days of a 30-day month on 30000 salary = 10000
        YearMonth nov = YearMonth.of(2026, 11);
        eq(Calc.activeDays(nov, l("2026-11-21"), null), 10);
        eq(Calc.activeDays(nov, l("2026-10-01"), null), 30);
        eq(Calc.activeDays(nov, l("2026-12-01"), null), 0);
        eq(Calc.activeDays(nov, l("2026-11-05"), l("2026-11-14")), 10);
        eq(Calc.activeDays(nov, null, l("2026-10-31")), 0);
        eq(Calc.proRata(d("30000"), 10, 30), "10000.00");
        eq(Calc.proRata(d("30000"), 10, 31), "9677.42");
        eq(Calc.proRata(d("2500"), 31, 31), "2500.00");
        eq(Calc.proRata(d("2500"), 0, 30), "0.00");
        eq(Calc.monthCharge(d("3000"), nov, l("2026-11-16"), null), "1500.00");   // joined on the 16th: 15 of 30 days
        eq(Calc.monthCharge(d("3000"), nov, l("2026-01-01"), l("2026-11-10")), "1000.00");   // left on the 10th
        // transport / hostel periods: tuition 3000 for the whole month, transport 900 from the 21st, hostel 600 for days 1-10 only
        var per = java.util.List.of(new Calc.Period("TRANSPORT", l("2026-11-21"), null, d("900")),
                new Calc.Period("HOSTEL", l("2026-01-01"), l("2026-11-10"), d("600")));
        eq(Calc.servicesCharge(per, "TRANSPORT", nov, l("2026-01-01"), null, false), "300.00");     // 10 of 30 days
        eq(Calc.servicesCharge(per, "HOSTEL", nov, l("2026-01-01"), null, false), "200.00");        // 10 of 30 days
        eq(Calc.studentMonthCharge(d("3000"), null, false, per, nov, l("2026-01-01"), null), "3500.00");
        eq(Calc.studentMonthCharge(d("3000"), d("10"), false, per, nov, l("2026-01-01"), null), "3200.00");   // 10% off tuition only
        eq(Calc.studentMonthCharge(d("3000"), null, true, per, nov, l("2026-01-01"), null), "0.00");           // free student
        // rejoin: transport 21-24 Nov, left, back on 27 Nov -> 4 + 4 days of 30
        var back = java.util.List.of(new Calc.Period("TRANSPORT", l("2026-11-21"), l("2026-11-24"), d("900")),
                new Calc.Period("TRANSPORT", l("2026-11-27"), null, d("900")));
        eq(Calc.servicesCharge(back, null, nov, l("2026-01-01"), null, false), "240.00");               // 8 of 30 days
        eq(Calc.servicesCharge(per, "TRANSPORT", nov, l("2026-01-01"), l("2026-11-25"), false), "150.00"); // student left on the 25th
        eq(Calc.servicesCharge(per, "TRANSPORT", YearMonth.of(2026, 12), l("2026-01-01"), null, false), "900.00"); // full month after joining
        // same result through the salary screen (working days 30, 20 inactive days)
        eq(Calc.netSalary(d("30000"), BigDecimal.ZERO, BigDecimal.ZERO, 30, 20), "10000.00");
        System.out.println("All " + n + " calculation checks passed");
    }
}
