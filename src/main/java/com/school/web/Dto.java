package com.school.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Request bodies with their validation rules. */
public final class Dto {
    private Dto() {}

    public static final String PASSWORD = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[^A-Za-z0-9]).{8,64}$";
    public static final String PASSWORD_MESSAGE = "Password needs 8-64 characters with upper, lower, number and symbol";
    static final String PHONE = "^$|^[0-9+\\- ]{10,15}$";
    static final String MONTH = "^\\d{4}-(0[1-9]|1[0-2])$";
    static final String USERNAME = "^[A-Za-z0-9._-]{4,30}$";

    public record Login(@NotBlank String username, @NotBlank String password) {}
    public record LoginOtp(@NotBlank String username, @NotBlank String password, @NotBlank String otp) {}
    public record Refresh(@NotBlank String refreshToken) {}
    public record Forgot(@NotBlank String username) {}
    public record Reset(@NotBlank String username, @NotBlank String otp,
                        @NotNull @Pattern(regexp = PASSWORD, message = PASSWORD_MESSAGE) String newPassword) {}
    public record ChangePassword(@NotBlank String currentPassword, @NotBlank String otp,
                                 @NotNull @Pattern(regexp = PASSWORD, message = PASSWORD_MESSAGE) String newPassword) {}

    public record SchoolInfo(@NotBlank @Size(max = 150) String name,
                             @NotBlank @Size(max = 60) String registrationNo,
                             @NotBlank @Size(max = 500) String address,
                             @NotBlank @Pattern(regexp = PHONE, message = "Enter a valid phone number") String phone,
                             @NotBlank @Email String email,
                             String website, String principalName) {}
    public record AccountOtp(@NotNull @Pattern(regexp = USERNAME, message = "4-30 letters, numbers, . _ -") String username,
                             @NotBlank @Email String email) {}
    public record NewAdmin(@NotNull @Pattern(regexp = USERNAME, message = "4-30 letters, numbers, . _ -") String username,
                           @NotBlank @Email String email,
                           @NotNull @Pattern(regexp = PASSWORD, message = PASSWORD_MESSAGE) String password,
                           @NotBlank(message = "Enter the OTP") String otp,
                           @NotNull @Valid SchoolInfo school) {}
    public record NewSuperadmin(@NotNull @Pattern(regexp = USERNAME, message = "4-30 letters, numbers, . _ -") String username,
                                @NotBlank @Email String email,
                                @NotNull @Pattern(regexp = PASSWORD, message = PASSWORD_MESSAGE) String password,
                                @NotBlank(message = "Enter the OTP") String otp) {}
    public record Suspend(boolean suspended) {}
    public record Plan(@NotNull Integer cycleMonths, @NotNull @DecimalMin("0") BigDecimal amount,
                       @NotNull LocalDate startDate, boolean keepOldCharges,
                       @Min(0) @Max(60) Integer graceDays) {}
    public record PaymentIn(@NotNull @DecimalMin("0.01") BigDecimal amount, @NotNull LocalDate paidOn,
                            @NotBlank String mode, @Size(max = 200) String note) {}

    public record ClassIn(@NotBlank @Size(max = 30) String name, @NotBlank @Size(max = 10) String section,
                          @NotNull @DecimalMin("0") BigDecimal monthlyFee) {}
    public record StudentIn(@NotNull Long classId, @NotBlank String admissionNo, String rollNo,
                            @NotBlank @Size(max = 100) String name, @Email String email,
                            @NotNull @Past LocalDate dob, @NotNull LocalDate admissionDate, String session,
                            @DecimalMin("0") BigDecimal tuitionFee, @DecimalMin("0") BigDecimal transportFee,
                            @DecimalMin("0") BigDecimal hostelFee,
                            @DecimalMin("0") @DecimalMax("100") BigDecimal discountPercent,
                            boolean freeStudent, @DecimalMin("0") BigDecimal openingDues,
                            Map<String, String> details,
                            /** Pickup point. Set = its fee is billed every month. Empty = no transport (transportFee is then used as typed). */
                            Long transportPointId) {}
    /** CSV import. classId set = every row goes to that class; empty = each row's Class (and Section) column decides. dryRun = only check. */
    public record StudentImport(Long classId, String session, Boolean dryRun,
                                @NotNull @Size(min = 1, max = 1000, message = "A file can have 1 to 1000 students") List<Map<String, String>> rows) {}
    public record Leave(@NotNull LocalDate leftOn, @NotBlank String reason) {}
    public record SubjectIn(@NotBlank String name, @Min(1) @Max(1000) int maxMarks, @Min(0) int passMarks) {}
    public record ExamIn(@NotBlank String name, @NotBlank String type, @NotBlank String session, LocalDate examDate,
                         java.util.Map<Long, LocalDate> subjectDates) {}
    public record MarkIn(@NotNull Long studentId, @NotNull Long subjectId, @DecimalMin("0") BigDecimal obtained,
                         boolean absent) {}
    public record Extra(@NotBlank String name, @NotNull @DecimalMin("0") BigDecimal amount) {}
    public record FeeIn(@NotNull Long studentId,
                        @Pattern(regexp = MONTH, message = "Use yyyy-MM") String fromMonth,
                        @Pattern(regexp = MONTH, message = "Use yyyy-MM") String toMonth,
                        @Valid List<Extra> extras, @DecimalMin("0") BigDecimal discount,
                        @NotNull @DecimalMin("0") BigDecimal paid, @NotBlank String mode,
                        @NotNull LocalDate paidOn, @Size(max = 200) String remark,
                        @Size(max = 200) String paymentReason,
                        /** Admin override of the months amount. Empty = the automatic (pro-rata) amount. */
                        @DecimalMin("0") BigDecimal monthsAmount) {}
    /** Admin edit of a saved receipt. monthsAmount empty = back to the automatic amount. */
    public record FeeEdit(@DecimalMin("0") BigDecimal monthsAmount, @NotNull @DecimalMin("0") BigDecimal discount,
                          @NotNull @DecimalMin("0") BigDecimal paid, @Size(max = 200) String remark,
                          @Size(max = 200) String paymentReason) {}
    /** Link children of one parent. name is optional (the father's name is used when empty). */
    public record FamilyIn(@Size(max = 150) String name, @NotNull @Size(min = 2, max = 20, message = "Choose 2 to 20 students") List<Long> studentIds) {}
    public record FamilyStudents(@NotNull @Size(min = 1, max = 20, message = "Choose 1 to 20 students") List<Long> studentIds) {}
    public record FamilyName(@NotBlank @Size(max = 150) String name) {}
    /**
     * What one child pays in a family payment. coverPending = pay the months not yet billed (the server finds them);
     * otherwise fromMonth / toMonth (both or neither) choose the months. paymentReason empty = the family's shared reason.
     */
    public record FamilyPayItem(@NotNull Long studentId, boolean coverPending,
                                @Pattern(regexp = MONTH, message = "Use yyyy-MM") String fromMonth,
                                @Pattern(regexp = MONTH, message = "Use yyyy-MM") String toMonth,
                                @Valid List<Extra> extras, @DecimalMin("0") BigDecimal discount,
                                @NotNull @DecimalMin("0") BigDecimal paid, @Size(max = 200) String paymentReason) {}
    /** One payment for one, some or all children. One receipt is made per child and they are printed together. */
    public record FamilyPay(@NotNull @Size(min = 1, max = 20, message = "Choose at least one child") List<@Valid FamilyPayItem> items,
                            @NotBlank String mode, @NotNull LocalDate paidOn,
                            @Size(max = 200) String paymentReason, @Size(max = 200) String remark) {}
    public record TransportPointIn(@NotBlank @Size(max = 100) String name, @NotNull @DecimalMin("0") BigDecimal fee, Boolean active) {}
    public record TransportChoice(Long pointId) {}
    /** Join transport (pointId) or hostel (fee) from a date; leave on a date. Dates cannot be in the future. */
    public record ServiceJoin(Long pointId, @DecimalMin("0") BigDecimal fee, @NotNull LocalDate from) {}
    public record ServiceLeave(@NotNull LocalDate on) {}
    /**
     * CSV import of transport. Each row names a student (admission no) and a pickup point ("Name - 600", or the name with a separate fee).
     * dryRun = only check. createPoints = a pickup point that does not exist yet is created (needs a fee in the file).
     */
    public record TransportImport(Boolean dryRun, Boolean createPoints,
                                  @NotNull @Size(min = 1, max = 2000, message = "A file can have 1 to 2000 rows") List<Map<String, String>> rows) {}
    public record StaffIn(@NotBlank String name, @NotBlank String category, @NotBlank String designation,
                          @Email String email, @Pattern(regexp = PHONE, message = "Enter a valid phone number") String phone,
                          @NotNull LocalDate joiningDate, LocalDate leftOn, @NotNull @DecimalMin("0") BigDecimal monthlySalary,
                          Map<String, String> details) {}
    public record SalaryIn(@NotNull @Pattern(regexp = MONTH, message = "Use yyyy-MM") String salaryMonth,
                           @NotNull @DecimalMin("0") BigDecimal basic, @DecimalMin("0") BigDecimal allowances,
                           @DecimalMin("0") BigDecimal deductions, @DecimalMin("0") BigDecimal hra,
                           @DecimalMin("0") BigDecimal da, @DecimalMin("0") BigDecimal bonus,
                           @DecimalMin("0") BigDecimal pf, @DecimalMin("0") BigDecimal tax,
                           @DecimalMin("0") BigDecimal otherDeduction, @Min(1) @Max(31) int workingDays,
                           @Min(0) @Max(31) int absentDays, @NotBlank String mode, @NotNull LocalDate paidOn,
                           String remark,
                           /** Money really paid now. Empty = pay everything (this month + any due). Less = the rest stays as due. More = advance. */
                           @DecimalMin("0") BigDecimal paidAmount,
                           /** Admin override of the net pay. Empty = the automatic amount. */
                           @DecimalMin("0") BigDecimal netPayOverride) {}
    /** Admin edit of a saved salary slip. netPay empty = back to the automatic amount. */
    public record SalaryEdit(@DecimalMin("0") BigDecimal netPay, @DecimalMin("0") BigDecimal paidAmount, @Size(max = 200) String remark) {}
    public record SessionIn(@NotBlank @Pattern(regexp = "^\\d{4}-\\d{4}$", message = "Use the form 2027-2028") String name) {}
    public record MailKeyIn(@NotBlank @Email String senderEmail, @Size(max = 100) String senderName, @Size(max = 200) String apiKey) {}
    /** type: STUDENTS (ids), STAFF (ids), CLASS (classId), ALL_STUDENTS, ALL_STAFF, CUSTOM (emails). {name} in the text is replaced for each person. */
    public record MailIn(@NotBlank String type, List<Long> ids, Long classId, List<@Email String> emails,
                         @NotBlank @Size(max = 200) String subject, @NotBlank @Size(max = 5000) String message, boolean copyMe) {}
    public record ExpenseIn(@NotBlank @Size(max = 60) String category, @NotBlank @Size(max = 120) String title,
                            @NotNull @DecimalMin(value = "0.01", message = "Amount must be more than 0") BigDecimal amount,
                            @NotNull LocalDate expenseDate, @Size(max = 120) String vendor, @Size(max = 60) String billNo,
                            @NotBlank String mode, @Size(max = 300) String remark) {}
}
