-- V13: a student who was given a TC is shown only in the TC Students section until the TC is undone.
ALTER TABLE students ADD COLUMN tc_issued boolean NOT NULL DEFAULT false;
-- TCs saved before this version: mark them, and give a leaving date to any that have none (stops further monthly fees).
UPDATE students s SET tc_issued = true, left_on = COALESCE(s.left_on, t.created_at::date)
FROM tc_records t WHERE t.student_id = s.id;
