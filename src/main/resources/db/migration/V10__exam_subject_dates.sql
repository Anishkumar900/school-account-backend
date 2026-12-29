-- date of each subject's paper in an exam, as JSON: {"<subjectId>":"2026-08-17"}
alter table exams add column if not exists subject_dates text;
