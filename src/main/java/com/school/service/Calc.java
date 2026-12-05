package com.school.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** Every automatic calculation (fees, salary, grades, subscription). Plain Java, no framework. */
public final class Calc {
    private Calc() {}

    public static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
    public static BigDecimal money(BigDecimal v) { return nz(v).setScale(2, RoundingMode.HALF_UP); }

    /** (tuition + transport + hostel) minus discount %. Discount applies to tuition only. */
    public static BigDecimal monthlyFee(BigDecimal tuition, BigDecimal transport, BigDecimal hostel,
                                        BigDecimal discountPercent, boolean free) {
        if (free) return money(BigDecimal.ZERO);
        BigDecimal off = nz(tuition).multiply(nz(discountPercent)).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        return money(nz(tuition).subtract(off).add(nz(transport)).add(nz(hostel)));
    }

    public static List<YearMonth> months(YearMonth from, YearMonth to) {
        List<YearMonth> out = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) out.add(m);
        return out;
    }

    /** Subscription cycles that have started. A new cycle is billed on its first day. */
    public static long cyclesStarted(LocalDate start, int cycleMonths, LocalDate today) {
        if (start == null || today.isBefore(start)) return 0;
        long n = ChronoUnit.MONTHS.between(start, today) / cycleMonths;
        while (!start.plusMonths(n * cycleMonths).isAfter(today)) n++;
        while (n > 0 && start.plusMonths((n - 1) * cycleMonths).isAfter(today)) n--;
        return n;
    }

    /** First day of the next unbilled cycle. */
    public static LocalDate nextDue(LocalDate start, int cycleMonths, LocalDate today) {
        return start.plusMonths(cyclesStarted(start, cycleMonths, today) * cycleMonths);
    }

    /**
     * First day NOT covered by money paid so far (so access runs up to the day before it).
     * Payments first clear old charges (billedBefore); every full cycleAmount after that buys one more cycle.
     * Returns null when the plan is free (amount 0): it never expires.
     */
    public static LocalDate paidUntil(LocalDate start, int cycleMonths, BigDecimal cycleAmount,
                                      BigDecimal billedBefore, BigDecimal totalPaid) {
        if (start == null || cycleAmount == null || cycleAmount.signum() <= 0) return null;
        BigDecimal left = nz(totalPaid).subtract(nz(billedBefore));
        long cycles = left.signum() <= 0 ? 0 : left.divideToIntegralValue(cycleAmount).min(BigDecimal.valueOf(1200)).longValue();
        return start.plusMonths(cycles * cycleMonths);
    }

    public static BigDecimal absentCut(BigDecimal basic, int workingDays, int absentDays) {
        if (workingDays <= 0 || absentDays <= 0) return money(BigDecimal.ZERO);
        return nz(basic).multiply(BigDecimal.valueOf(absentDays))
                .divide(BigDecimal.valueOf(workingDays), 2, RoundingMode.HALF_UP);
    }

    public static BigDecimal netSalary(BigDecimal basic, BigDecimal allowances, BigDecimal deductions,
                                       int workingDays, int absentDays) {
        return money(nz(basic).add(nz(allowances)).subtract(nz(deductions))
                .subtract(absentCut(basic, workingDays, absentDays)));
    }

    /** Money really paid on a salary slip. Old slips have no paid amount: they were paid in full. */
    public static BigDecimal paidOrNet(BigDecimal paidAmount, BigDecimal netPay) {
        return paidAmount != null ? paidAmount : nz(netPay);
    }

    /** Due left after a month: due brought forward + this month's net pay - money paid. Negative = advance. */
    public static BigDecimal dueAfter(BigDecimal carried, BigDecimal netPay, BigDecimal paid) {
        return money(nz(carried).add(nz(netPay)).subtract(nz(paid)));
    }

    public static double percent(double got, double max) {
        return max <= 0 ? 0 : Math.round(got * 10000.0 / max) / 100.0;
    }

    public static String grade(double pct) {
        if (pct >= 90) return "A+";
        if (pct >= 80) return "A";
        if (pct >= 70) return "B+";
        if (pct >= 60) return "B";
        if (pct >= 50) return "C";
        if (pct >= 33) return "D";
        return "F";
    }
}
