-- V5: identity card pictures (front and back) of a student.
ALTER TABLE students ADD COLUMN id_front_url varchar(500);
ALTER TABLE students ADD COLUMN id_back_url  varchar(500);
