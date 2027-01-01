-- What happened to a return is never rewritten, not even by the service's own database account.
CREATE TRIGGER return_status_history_no_update BEFORE UPDATE ON return_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'return_status_history is append-only';
CREATE TRIGGER return_status_history_no_delete BEFORE DELETE ON return_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'return_status_history is append-only';
CREATE TRIGGER return_approval_no_update BEFORE UPDATE ON return_approval FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'return_approval is append-only: a decision stands';
CREATE TRIGGER return_approval_no_delete BEFORE DELETE ON return_approval FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'return_approval is append-only: a decision stands';
CREATE TRIGGER return_eligibility_no_update BEFORE UPDATE ON return_eligibility FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'return_eligibility is append-only: how the policy was applied stands';
CREATE TRIGGER return_eligibility_no_delete BEFORE DELETE ON return_eligibility FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'return_eligibility is append-only: how the policy was applied stands';
CREATE TRIGGER return_inspection_no_update BEFORE UPDATE ON return_inspection FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'return_inspection is append-only: an inspection stands';
CREATE TRIGGER return_inspection_no_delete BEFORE DELETE ON return_inspection FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'return_inspection is append-only: an inspection stands';
CREATE TRIGGER refund_result_no_update BEFORE UPDATE ON refund_result FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'refund_result is append-only: what the payment provider answered stands';
CREATE TRIGGER refund_result_no_delete BEFORE DELETE ON refund_result FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'refund_result is append-only: what the payment provider answered stands';
CREATE TRIGGER disposal_record_no_update BEFORE UPDATE ON disposal_record FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'disposal_record is append-only: what was destroyed stands';
CREATE TRIGGER disposal_record_no_delete BEFORE DELETE ON disposal_record FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'disposal_record is append-only: what was destroyed stands';
