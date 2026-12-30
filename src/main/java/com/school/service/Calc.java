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

    /** Admit cards stay available until this many months after the last paper of the exam. */
    public static final int ADMIT_MONTHS = 2;

    /** Subject dates are stored as {"12":"2026-08-17",...}. Returns subject id -> date. */
    public static java.util.Map<Long, LocalDate> subjectDates(String json) {
        java.util.Map<Long, LocalDate> out = new java.util.LinkedHashMap<>();
        if (json == null) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"(\\d+)\":\"(\\d{4}-\\d{2}-\\d{2})\"").matcher(json);
        while (m.find()) out.put(Long.parseLong(m.group(1)), LocalDate.parse(m.group(2)));
        return out;
    }

    public static String subjectDatesJson(java.util.Map<Long, LocalDate> dates) {
        if (dates.isEmpty()) return null;
        return dates.entrySet().stream().map(e -> "\"" + e.getKey() + "\":\"" + e.getValue() + "\"")
                .collect(java.util.stream.Collectors.joining(",", "{", "}"));
    }

    /** The day the exam is complete: the latest of the exam date and the subject dates (null = no date at all). */
    public static LocalDate examEnd(LocalDate examDate, String subjectDatesJson) {
        LocalDate end = examDate;
        for (LocalDate d : subjectDates(subjectDatesJson).values()) if (end == null || d.isAfter(end)) end = d;
        return end;
    }

    public static boolean admitOpen(LocalDate examEnd, LocalDate today) {
        return examEnd == null || !today.isAfter(examEnd.plusMonths(ADMIT_MONTHS));
    }

    /** Orders admission numbers like 12/2026: by the year after the slash, then by the number. */
    public static int compareAdmissionNo(String a, String b) {
        long[] x = admissionKey(a), y = admissionKey(b);
        return x[0] != y[0] ? Long.compare(x[0], y[0]) : Long.compare(x[1], y[1]);
    }

    private static long[] admissionKey(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,15})\\s*/\\s*(\\d{4})\\s*$").matcher(s);
        if (m.find()) return new long[]{Long.parseLong(m.group(2)), Long.parseLong(m.group(1))};
        m = java.util.regex.Pattern.compile("(\\d{1,15})\\D*$").matcher(s);
        return new long[]{0, m.find() ? Long.parseLong(m.group(1)) : 0};
    }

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

    // ---- pro-rata: charge only the days a student was enrolled / a staff member was working ----

    /** Days of month m that fall between from and to (both included). A null limit means "no limit". */
    public static int activeDays(YearMonth m, LocalDate from, LocalDate to) {
        LocalDate first = m.atDay(1), last = m.atEndOfMonth();
        LocalDate start = from != null && from.isAfter(first) ? from : first;
        LocalDate end = to != null && to.isBefore(last) ? to : last;
        return start.isAfter(end) ? 0 : (int) ChronoUnit.DAYS.between(start, end) + 1;
    }

    /** amount x activeDays / daysInMonth. A full month is returned as it is, so full months never suffer rounding. */
    public static BigDecimal proRata(BigDecimal amount, int activeDays, int daysInMonth) {
        if (daysInMonth <= 0 || activeDays <= 0) return money(BigDecimal.ZERO);
        if (activeDays >= daysInMonth) return money(amount);
        return nz(amount).multiply(BigDecimal.valueOf(activeDays))
                .divide(BigDecimal.valueOf(daysInMonth), 2, RoundingMode.HALF_UP);
    }

    /** What one month costs for someone active from..to (e.g. admission day to leaving day). */
    public static BigDecimal monthCharge(BigDecimal monthlyRate, YearMonth m, LocalDate from, LocalDate to) {
        return proRata(monthlyRate, activeDays(m, from, to), m.lengthOfMonth());
    }

    // ---- transport / hostel periods: a month is billed for the days each period overlaps it ----

    /** One stretch of transport or hostel. end = last day of service, null = still on. */
    public record Period(String kind, LocalDate start, LocalDate end, BigDecimal fee) {}

    private static LocalDate later(LocalDate a, LocalDate b) { return a == null ? b : b == null ? a : a.isAfter(b) ? a : b; }
    private static LocalDate earlier(LocalDate a, LocalDate b) { return a == null ? b : b == null ? a : a.isBefore(b) ? a : b; }

    /**
     * Transport and/or hostel charge of one month (kind null = both). Every period counts only for the days
     * it overlaps the student's enrolment (admission day to leaving day). Free students pay nothing.
     */
    public static BigDecimal servicesCharge(List<Period> periods, String kind, YearMonth m, LocalDate admission, LocalDate left, boolean free) {
        BigDecimal sum = BigDecimal.ZERO;
        if (free || periods == null) return money(sum);
        for (Period p : periods) {
            if (kind != null && !kind.equals(p.kind())) continue;
            int days = activeDays(m, later(p.start(), admission), earlier(p.end(), left));
            sum = sum.add(proRata(p.fee(), days, m.lengthOfMonth()));
        }
        return money(sum);
    }

    /** Everything one month costs: tuition (after discount) for the enrolled days + transport and hostel for their days. */
    public static BigDecimal studentMonthCharge(BigDecimal tuition, BigDecimal discountPercent, boolean free, List<Period> periods,
                                                YearMonth m, LocalDate admission, LocalDate left) {
        BigDecimal tuitionNet = monthlyFee(tuition, null, null, discountPercent, free);
        return money(monthCharge(tuitionNet, m, admission, left).add(servicesCharge(periods, null, m, admission, left, free)));
    }

    /**
     * The same month charge split in three: [tuition, transport, hostel]. Each part is a whole amount of money,
     * so the three always add up to exactly studentMonthCharge.
     */
    public static BigDecimal[] monthParts(BigDecimal tuition, BigDecimal discountPercent, boolean free, List<Period> periods,
                                          YearMonth m, LocalDate admission, LocalDate left) {
        BigDecimal tuitionNet = monthlyFee(tuition, null, null, discountPercent, free);
        return new BigDecimal[]{ money(monthCharge(tuitionNet, m, admission, left)),
                servicesCharge(periods, "TRANSPORT", m, admission, left, free),
                servicesCharge(periods, "HOSTEL", m, admission, left, free) };
    }

    /**
     * Splits a months amount into [tuition, transport, hostel]. When the amount is the automatic one, the parts are the automatic parts.
     * When an admin typed another amount, transport and hostel keep their share of it and tuition takes the rest, so the three
     * still add up to exactly that amount.
     */
    public static BigDecimal[] splitAmount(BigDecimal total, BigDecimal[] auto) {
        BigDecimal t = money(total);
        BigDecimal sum = auto[0].add(auto[1]).add(auto[2]);
        if (t.compareTo(sum) == 0) return new BigDecimal[]{ auto[0], auto[1], auto[2] };
        if (sum.signum() == 0) return new BigDecimal[]{ t, money(BigDecimal.ZERO), money(BigDecimal.ZERO) };
        BigDecimal tr = t.multiply(auto[1]).divide(sum, 2, RoundingMode.HALF_UP);
        BigDecimal h = t.multiply(auto[2]).divide(sum, 2, RoundingMode.HALF_UP);
        return new BigDecimal[]{ money(t.subtract(tr).subtract(h)), tr, h };
    }

    /** Groups months (yyyy-MM) into runs of consecutive months: [Apr, May, Jul] -> [Apr..May], [Jul..Jul]. */
    public static List<YearMonth[]> runs(List<String> months) {
        List<YearMonth[]> out = new ArrayList<>();
        YearMonth from = null, prev = null;
        for (String p : new java.util.TreeSet<>(months)) {
            YearMonth m = YearMonth.parse(p);
            if (prev != null && m.equals(prev.plusMonths(1))) { prev = m; continue; }
            if (from != null) out.add(new YearMonth[]{from, prev});
            from = m; prev = m;
        }
        if (from != null) out.add(new YearMonth[]{from, prev});
        return out;
    }

    /** Transport part of a monthly fee. Free students pay nothing. */
    public static BigDecimal transportPart(BigDecimal transport, boolean free) {
        return free ? money(BigDecimal.ZERO) : money(transport);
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
