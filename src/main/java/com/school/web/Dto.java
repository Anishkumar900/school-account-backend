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
                            Map<String, String> details) {}
    public record Leave(@NotNull LocalDate leftOn, @NotBlank String reason) {}
    public record SubjectIn(@NotBlank String name, @Min(1) @Max(1000) int maxMarks, @Min(0) int passMarks) {}
    public record ExamIn(@NotBlank String name, @NotBlank String type, @NotBlank String session, LocalDate examDate) {}
    public record MarkIn(@NotNull Long studentId, @NotNull Long subjectId, @DecimalMin("0") BigDecimal obtained,
                         boolean absent) {}
    public record Extra(@NotBlank String name, @NotNull @DecimalMin("0") BigDecimal amount) {}
    public record FeeIn(@NotNull Long studentId,
                        @Pattern(regexp = MONTH, message = "Use yyyy-MM") String fromMonth,
                        @Pattern(regexp = MONTH, message = "Use yyyy-MM") String toMonth,
                        @Valid List<Extra> extras, @DecimalMin("0") BigDecimal discount,
                        @NotNull @DecimalMin("0") BigDecimal paid, @NotBlank String mode,
                        @NotNull LocalDate paidOn, @Size(max = 200) String remark) {}
    public record StaffIn(@NotBlank String name, @NotBlank String category, @NotBlank String designation,
                          @Email String email, @Pattern(regexp = PHONE, message = "Enter a valid phone number") String phone,
                          @NotNull LocalDate joiningDate, @NotNull @DecimalMin("0") BigDecimal monthlySalary,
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
                           @DecimalMin("0") BigDecimal paidAmount) {}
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
