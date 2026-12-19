-- What happened at receiving is never rewritten, not even by the service's own database account.
CREATE TRIGGER receipt_status_history_no_update BEFORE UPDATE ON receipt_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'receipt_status_history is append-only';
CREATE TRIGGER receipt_status_history_no_delete BEFORE DELETE ON receipt_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'receipt_status_history is append-only';
