-- V7: why a fee was paid (tuition, exam fee, old dues, ...), shown on the receipt and in the fee reports.
ALTER TABLE fee_receipts ADD COLUMN payment_reason varchar(200);
