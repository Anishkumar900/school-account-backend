package com.school.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** All database tables. Every school-owned table has schoolId, so one school can never read another's data. */
public final class Models {
    private Models() {}

    public enum Role { SUPERADMIN, ADMIN }
    public enum Status { ACTIVE, SUSPENDED, DELETED }

    @MappedSuperclass
    public static class Base {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        @Column(updatable = false) public Instant createdAt = Instant.now();
    }

    @MappedSuperclass
    public static class Owned extends Base {
        @Column(nullable = false) public Long schoolId;
    }

    @Entity @Table(name = "users")
    public static class User extends Base {
        @Column(nullable = false, unique = true) public String username;
        @Column(nullable = false, unique = true) public String email;
        @JsonIgnore @Column(nullable = false) public String passwordHash;
        @Enumerated(EnumType.STRING) public Role role;
        @Enumerated(EnumType.STRING) public Status status = Status.ACTIVE;
        public boolean owner;
        public Long schoolId;
        @JsonIgnore public int failedLogins;
        @JsonIgnore public Instant lockedUntil;
        /** Increased on logout-everywhere / password change; older access tokens stop working. */
        @JsonIgnore public int tokenVersion;
        /** Why the account is suspended: SUBSCRIPTION (automatic, lifted by itself after payment) or null/MANUAL (by a superadmin). */
        @JsonIgnore public String suspendReason;
    }

    @Entity(name = "RefreshToken") @Table(name = "refresh_tokens")
    public static class RefreshToken extends Base {
        public Long userId;
        @Column(unique = true, length = 64) public String tokenHash;
        public Instant expiresAt;
    }

    @Entity(name = "Otp") @Table(name = "otps", uniqueConstraints = @UniqueConstraint(columnNames = {"purpose", "subject"}))
    public static class Otp extends Base {
        public String purpose;
        public String subject;
        public String codeHash;
        public Instant expiresAt;
        public Instant sentAt;
        public int attempts;
    }

    @Entity @Table(name = "schools")
    public static class School extends Base {
        public String name;
        public String registrationNo;
        @Column(length = 500) public String address;
        public String phone;
        public String email;
        public String website;
        public String principalName;
        public String logoUrl;
        public boolean deleted;
        /** No longer used: email is sent with Brevo now. Kept so old rows still load; V3 migration clears the values. */
        public String smtpEmail;
        @JsonIgnore @Column(length = 600) public String smtpPasswordEnc;
        // subscription
        public Integer cycleMonths;
        public BigDecimal cycleAmount;
        public LocalDate planStart;
        public BigDecimal billedBefore = BigDecimal.ZERO;
        /** Days this school may stay unpaid before its admin is suspended automatically. Null = use the default; 0 = suspend the moment the paid time is over. */
        public Integer graceDays;
        /** The school's own Brevo sender (optional). When a key is saved, this school's emails use it instead of the system key. */
        public String mailFromEmail;
        public String mailFromName;
        @JsonIgnore @Column(length = 600) public String mailKeyEnc;
    }

    @Entity @Table(name = "subscription_payments")
    public static class Payment extends Owned {
        public BigDecimal amount;
        public LocalDate paidOn;
        public String mode;
        public String note;
    }

    @Entity(name = "Audit") @Table(name = "audit_log")
    public static class Audit extends Base {
        public String actor;
        public String action;
        @Column(length = 500) public String detail;
    }

    @Entity @Table(name = "classes", uniqueConstraints = @UniqueConstraint(columnNames = {"schoolId", "name", "section"}))
    public static class SchoolClass extends Owned {
        public String name;
        public String section;
        public BigDecimal monthlyFee;
    }

    @Entity @Table(name = "students", uniqueConstraints = @UniqueConstraint(columnNames = {"schoolId", "admissionNo"}))
    public static class Student extends Owned implements Cloneable {
        /** A detached copy, used to show a student as they were in an older session without touching the saved row. */
        public Student copy() {
            try { return (Student) clone(); }
            catch (CloneNotSupportedException e) { throw new IllegalStateException(e); }
        }

        public Long classId;
        public String admissionNo;
        public String rollNo;
        public String name;
        public String email;
        public LocalDate dob;
        public LocalDate admissionDate;
        public String session;
        public BigDecimal tuitionFee;
        public BigDecimal transportFee;
        public BigDecimal hostelFee;
        /** Pickup point chosen for this student. While set, transportFee always equals that point's fee. Null = no transport (or a hand-typed fee). */
        public Long transportPointId;
        /** Siblings share a family. Null = not linked to anyone. */
        public Long familyId;
        public BigDecimal discountPercent;
        public boolean freeStudent;
        public BigDecimal openingDues;
        public boolean active = true;
        public LocalDate leftOn;
        public String leaveReason;
        /** A TC was given: shown only under TC Students until it is undone. Fee records stay. */
        public boolean tcIssued;
        public String photoUrl;
        public String fatherPhotoUrl;
        public String motherPhotoUrl;
        /** Identity card (Aadhaar or any other ID), front and back. The type of card is kept in details (idType). */
        @Column(length = 500) public String idFrontUrl;
        @Column(length = 500) public String idBackUrl;
        /** Parents, address, Aadhaar etc. as encrypted JSON. */
        @JsonIgnore @Column(columnDefinition = "TEXT") public String detailsEnc;
    }

    @Entity @Table(name = "subjects", uniqueConstraints = @UniqueConstraint(columnNames = {"classId", "name"}))
    public static class Subject extends Owned {
        public Long classId;
        public String name;
        public int maxMarks;
        public int passMarks;
    }

    @Entity @Table(name = "exams")
    public static class Exam extends Owned {
        public Long classId;
        public String name;
        public String type;
        public String session;
        public LocalDate examDate;
        /** Date of each subject's paper as JSON: {"12":"2026-08-17"} (subject id -> date). */
        @Column(columnDefinition = "TEXT") public String subjectDates;
    }

    @Entity @Table(name = "marks", uniqueConstraints = @UniqueConstraint(columnNames = {"examId", "studentId", "subjectId"}))
    public static class Mark extends Owned {
        public Long examId;
        public Long studentId;
        public Long subjectId;
        public BigDecimal obtained;
        public boolean absent;
    }

    @Entity @Table(name = "fee_receipts")
    public static class FeeReceipt extends Owned {
        public Long studentId;
        /** Months covered, as yyyy-MM. Both null for a dues-only payment. */
        public String fromMonth;
        public String toMonth;
        public BigDecimal monthlyRate;
        public BigDecimal monthsAmount;
        /** What the system worked out for the months (pro-rata for part months). Differs from monthsAmount when an admin overrode it. */
        public BigDecimal monthsAutoAmount;
        /** Extra heads as JSON: [{"name":"Exam Fee","amount":200}] */
        @Column(columnDefinition = "TEXT") public String extrasJson;
        public BigDecimal extrasAmount;
        public BigDecimal discount;
        public BigDecimal paid;
        public BigDecimal duesAfter;
        public String mode;
        public LocalDate paidOn;
        public String remark;
        /** What the months amount was made of. Null on old receipts. They always add up to monthsAmount. */
        public BigDecimal tuitionAmount;
        public BigDecimal transportAmount;
        public BigDecimal hostelAmount;
        /** Shared by the receipts of one "pay for the family" payment. Null = a normal single-student receipt. */
        @Column(length = 40) public String payGroup;
        /** Why the money was paid, e.g. "Tuition fee", "Exam fee", "Old dues". */
        @Column(length = 200) public String paymentReason;
    }

    @Entity @Table(name = "staff")
    public static class Staff extends Owned {
        public String name;
        public String category;
        public String designation;
        public String email;
        public String phone;
        public LocalDate joiningDate;
        /** Last working day. Null = still working. */
        public LocalDate leftOn;
        public BigDecimal monthlySalary;
        public boolean active = true;
        public String photoUrl;
        @JsonIgnore @Column(columnDefinition = "TEXT") public String detailsEnc;
    }

    @Entity @Table(name = "salary_slips", uniqueConstraints = @UniqueConstraint(columnNames = {"staffId", "salaryMonth"}))
    public static class SalarySlip extends Owned {
        public Long staffId;
        public String salaryMonth;
        public BigDecimal basic;
        public BigDecimal allowances;
        public BigDecimal deductions;
        /** Breakdown of allowances (hra + da + bonus) and deductions (pf + tax + other). Null on old slips. */
        public BigDecimal hra;
        public BigDecimal da;
        public BigDecimal bonus;
        public BigDecimal pf;
        public BigDecimal tax;
        public BigDecimal otherDeduction;
        public int workingDays;
        public int absentDays;
        public BigDecimal absentCut;
        public BigDecimal netPay;
        /** Net pay as worked out by the system. netPay differs when an admin overrode it (netOverridden = true). Null on old slips. */
        public BigDecimal autoNetPay;
        public boolean netOverridden;
        /** Money really paid. Null on old slips = paid in full. */
        public BigDecimal paidAmount;
        /** Due brought from earlier months (negative = advance paid earlier). */
        public BigDecimal carriedDue;
        /** carriedDue + netPay - paidAmount. */
        public BigDecimal dueAfter;
        public String mode;
        public LocalDate paidOn;
        public String remark;
    }

    /** Children of one parent. Students point to it with familyId; their fees stay separate but can be seen and paid together. */
    @Entity @Table(name = "families")
    public static class Family extends Owned {
        public String name;
    }

    /** A bus stop / pickup point with its own monthly fee. A school can have any number of them. */
    @Entity @Table(name = "transport_points", uniqueConstraints = @UniqueConstraint(columnNames = {"schoolId", "name"}))
    public static class TransportPoint extends Owned {
        public String name;
        @Column(precision = 12, scale = 2, nullable = false) public BigDecimal fee;
        public boolean active = true;
    }

    /**
     * One stretch of time a student used transport or hostel. A student can have many (join, leave, rejoin).
     * endDate is the last day of service; null means the student is still on it.
     */
    @Entity @Table(name = "student_services")
    public static class StudentService extends Owned {
        public Long studentId;
        /** TRANSPORT or HOSTEL */
        public String kind;
        public Long pointId;
        @Column(precision = 12, scale = 2, nullable = false) public BigDecimal fee;
        public LocalDate startDate;
        public LocalDate endDate;
    }

    /** How a student was during a session, saved at promotion time. */
    @Entity(name = "StudentHistory") @Table(name = "student_history")
    public static class StudentHistory extends Owned {
        public Long studentId;
        public String session;
        /** PROMOTED, DETAINED or PASSED_OUT */
        public String result;
        public Long classId;
        public String rollNo;
        public String studentSession;
        public BigDecimal tuitionFee;
        public BigDecimal transportFee;
        public BigDecimal hostelFee;
        public Long transportPointId;
        public BigDecimal discountPercent;
        public boolean freeStudent;
        public LocalDate leftOn;
        public String leaveReason;
    }

    /** Academic year of one school, e.g. 2027-2028 (April to March). */
    @Entity(name = "AcademicSession") @Table(name = "academic_sessions", uniqueConstraints = @UniqueConstraint(columnNames = {"schoolId", "name"}))
    public static class AcademicSession extends Owned {
        public String name;
    }

    /** Extra school expense (bus fuel, maintenance, electricity ...). month and session are worked out from the date when saving. */
    @Entity @Table(name = "expenses", indexes = {@Index(columnList = "schoolId,expenseDate")})
    public static class Expense extends Owned {
        public String category;
        public String title;
        @Column(precision = 12, scale = 2) public BigDecimal amount;
        public LocalDate expenseDate;
        /** yyyy-MM */
        public String expenseMonth;
        /** academic year April to March, e.g. 2026-2027 */
        public String session;
        public String vendor;
        public String billNo;
        public String mode;
        @Column(length = 300) public String remark;
    }

    @Entity @Table(name = "tc_records")
    public static class TcRecord extends Owned {
        @Column(unique = true) public Long studentId;
        /** Every value printed on the Transfer Certificate, as encrypted JSON. */
        @Column(columnDefinition = "TEXT") public String dataEnc;
    }
}
