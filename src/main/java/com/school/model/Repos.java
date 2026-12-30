package com.school.model;

import com.school.model.Models.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public final class Repos {
    private Repos() {}

    @NoRepositoryBean
    public interface OwnedRepo<T extends Owned> extends JpaRepository<T, Long> {
        Optional<T> findByIdAndSchoolId(Long id, Long schoolId);
        List<T> findBySchoolId(Long schoolId);
    }

    public interface Users extends JpaRepository<User, Long> {
        Optional<User> findByUsernameIgnoreCaseOrEmailIgnoreCase(String username, String email);
        boolean existsByUsernameIgnoreCase(String username);
        boolean existsByEmailIgnoreCase(String email);
        Optional<User> findBySchoolId(Long schoolId);
        List<User> findByRole(Role role);
        long countByRole(Role role);
    }
    public interface RefreshTokens extends JpaRepository<RefreshToken, Long> {
        Optional<RefreshToken> findByTokenHash(String hash);
        List<RefreshToken> findByUserId(Long userId);
        @Transactional @Modifying @Query("delete from RefreshToken t where t.expiresAt < :cutoff")
        int deleteExpired(@Param("cutoff") Instant cutoff);
    }
    public interface Otps extends JpaRepository<Otp, Long> {
        Optional<Otp> findByPurposeAndSubject(String purpose, String subject);
        @Transactional @Modifying @Query("delete from Otp o where o.expiresAt < :cutoff")
        int deleteExpired(@Param("cutoff") Instant cutoff);
    }
    public interface Schools extends JpaRepository<School, Long> {
        List<School> findByDeletedFalseOrderByNameAsc();
    }
    public interface Payments extends OwnedRepo<Payment> {}
    public interface Audits extends JpaRepository<Audit, Long> {
        List<Audit> findTop200ByOrderByIdDesc();
        @Transactional @Modifying @Query("delete from Audit a where a.createdAt < :cutoff")
        int deleteOlderThan(@Param("cutoff") Instant cutoff);
    }
    public interface Classes extends OwnedRepo<SchoolClass> {
        long countBySchoolId(Long schoolId);
    }
    public interface Students extends OwnedRepo<Student> {
        List<Student> findBySchoolIdAndClassIdAndActiveTrue(Long schoolId, Long classId);
        List<Student> findBySchoolIdAndActiveTrue(Long schoolId);
        List<Student> findBySchoolIdAndTcIssuedTrue(Long schoolId);
        long countBySchoolIdAndActiveTrueAndTcIssuedFalse(Long schoolId);
        long countBySchoolIdAndClassIdAndActiveTrue(Long schoolId, Long classId);
        long countBySchoolIdAndActiveTrue(Long schoolId);
        boolean existsBySchoolIdAndAdmissionNo(Long schoolId, String admissionNo);
        List<Student> findBySchoolIdAndFamilyId(Long schoolId, Long familyId);
        List<Student> findBySchoolIdAndTransportPointId(Long schoolId, Long transportPointId);
    }
    public interface StudentServices extends OwnedRepo<StudentService> {
        List<StudentService> findByStudentIdOrderByStartDateAsc(Long studentId);
        List<StudentService> findBySchoolIdAndPointIdAndEndDateIsNull(Long schoolId, Long pointId);
    }
    public interface Histories extends OwnedRepo<StudentHistory> {
        List<StudentHistory> findByStudentId(Long studentId);
    }
    public interface TcRecords extends OwnedRepo<TcRecord> {
        Optional<TcRecord> findByStudentId(Long studentId);
    }
    public interface Families extends OwnedRepo<Family> {}
    public interface TransportPoints extends OwnedRepo<TransportPoint> {
        List<TransportPoint> findBySchoolIdOrderByNameAsc(Long schoolId);
    }
    public interface Subjects extends OwnedRepo<Subject> {
        List<Subject> findBySchoolIdAndClassId(Long schoolId, Long classId);
    }
    public interface Exams extends OwnedRepo<Exam> {
        List<Exam> findBySchoolIdAndClassId(Long schoolId, Long classId);
    }
    public interface Marks extends OwnedRepo<Mark> {
        List<Mark> findByExamId(Long examId);
        List<Mark> findByStudentId(Long studentId);
        List<Mark> findBySubjectId(Long subjectId);
    }
    public interface FeeReceipts extends OwnedRepo<FeeReceipt> {
        List<FeeReceipt> findByStudentIdOrderByIdDesc(Long studentId);
        List<FeeReceipt> findBySchoolIdAndPayGroupOrderByIdAsc(Long schoolId, String payGroup);
    }
    public interface StaffRepo extends OwnedRepo<Staff> {
        long countBySchoolIdAndActiveTrue(Long schoolId);
    }
    public interface SalarySlips extends OwnedRepo<SalarySlip> {
        List<SalarySlip> findByStaffIdOrderBySalaryMonthDesc(Long staffId);
        boolean existsByStaffIdAndSalaryMonth(Long staffId, String salaryMonth);
    }
    public interface Sessions extends OwnedRepo<AcademicSession> {
        boolean existsBySchoolIdAndName(Long schoolId, String name);
    }
    public interface Expenses extends OwnedRepo<Expense> {
        List<Expense> findBySchoolIdOrderByExpenseDateDescIdDesc(Long schoolId);
    }
}
