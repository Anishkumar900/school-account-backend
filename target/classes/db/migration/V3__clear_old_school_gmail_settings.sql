-- V3: email is now sent with Resend, so the per-school Gmail address and the stored (encrypted) Gmail App Password
-- are no longer used. Remove the old secrets. The two columns stay so the Java entity still matches the table.
UPDATE schools SET smtp_email = NULL, smtp_password_enc = NULL
WHERE smtp_email IS NOT NULL OR smtp_password_enc IS NOT NULL;
