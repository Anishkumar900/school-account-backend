-- V2: Supabase publishes every table in the "public" schema through its web API (PostgREST).
-- This app talks to the database directly and never uses that API, so we switch Row Level Security ON
-- and add no policies: the web API then sees nothing. The app's own database user is not affected.
-- Safe on a normal PostgreSQL server too (it only turns on a switch).
ALTER TABLE users                 ENABLE ROW LEVEL SECURITY;
ALTER TABLE refresh_tokens        ENABLE ROW LEVEL SECURITY;
ALTER TABLE otps                  ENABLE ROW LEVEL SECURITY;
ALTER TABLE schools               ENABLE ROW LEVEL SECURITY;
ALTER TABLE subscription_payments ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_log             ENABLE ROW LEVEL SECURITY;
ALTER TABLE classes               ENABLE ROW LEVEL SECURITY;
ALTER TABLE students              ENABLE ROW LEVEL SECURITY;
ALTER TABLE subjects              ENABLE ROW LEVEL SECURITY;
ALTER TABLE exams                 ENABLE ROW LEVEL SECURITY;
ALTER TABLE marks                 ENABLE ROW LEVEL SECURITY;
ALTER TABLE fee_receipts          ENABLE ROW LEVEL SECURITY;
ALTER TABLE staff                 ENABLE ROW LEVEL SECURITY;
ALTER TABLE salary_slips          ENABLE ROW LEVEL SECURITY;
ALTER TABLE expenses              ENABLE ROW LEVEL SECURITY;
