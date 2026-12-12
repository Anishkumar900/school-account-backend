package com.school.service;

import com.school.model.Models.*;
import com.school.model.Repos;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.ArrayList;
import java.util.List;

/**
 * Siblings under one parent. A family is only a link: every child keeps their own fees, receipts and dues.
 * A family always has at least two children; when linking leaves fewer, the family is removed by itself.
 */
@Service
public class FamilyService {
    private final Repos.Families families;
    private final Repos.Students students;

    public FamilyService(Repos.Families families, Repos.Students students) {
        this.families = families;
        this.students = students;
    }

    public List<Student> members(Long schoolId, Long familyId) { return students.findBySchoolIdAndFamilyId(schoolId, familyId); }

    private static void mustBeFree(List<Student> list, Long familyId) {
        for (Student s : list)
            if (s.familyId != null && !s.familyId.equals(familyId))
                throw ApiException.conflict(s.name + " is already linked to another family. Remove " + s.name + " from it first");
    }

    @Transactional
    public Family create(Long schoolId, String name, List<Student> list) {
        if (list.size() < 2) throw ApiException.bad("A family needs at least 2 children");
        mustBeFree(list, null);
        Family f = new Family();
        f.schoolId = schoolId;
        f.name = name;
        families.save(f);
        for (Student s : list) { s.familyId = f.id; students.save(s); }
        return f;
    }

    @Transactional
    public void add(Family f, List<Student> list) {
        mustBeFree(list, f.id);
        for (Student s : list) { s.familyId = f.id; students.save(s); }
    }

    /** Takes one child out. If fewer than 2 remain, the whole family is dissolved. */
    @Transactional
    public void unlink(Student s) {
        Long fid = s.familyId;
        if (fid == null) return;
        s.familyId = null;
        students.save(s);
        List<Student> rest = students.findBySchoolIdAndFamilyId(s.schoolId, fid);
        if (rest.size() < 2) dissolve(s.schoolId, fid);
    }

    @Transactional
    public void dissolve(Long schoolId, Long familyId) {
        for (Student m : students.findBySchoolIdAndFamilyId(schoolId, familyId)) { m.familyId = null; students.save(m); }
        families.findByIdAndSchoolId(familyId, schoolId).ifPresent(families::delete);
    }

    public List<Student> byIds(Long schoolId, List<Long> ids) {
        List<Student> out = new ArrayList<>();
        for (Long id : new java.util.LinkedHashSet<>(ids))
            out.add(students.findByIdAndSchoolId(id, schoolId).orElseThrow(() -> ApiException.notFound("Student")));
        return out;
    }
}
