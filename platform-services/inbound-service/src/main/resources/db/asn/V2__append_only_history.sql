-- ASN history and what receiving reported against it are never rewritten.
CREATE TRIGGER asn_status_history_no_update BEFORE UPDATE ON asn_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'asn_status_history is append-only';
CREATE TRIGGER asn_status_history_no_delete BEFORE DELETE ON asn_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'asn_status_history is append-only';
CREATE TRIGGER asn_receipt_projection_no_update BEFORE UPDATE ON asn_receipt_projection FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'asn_receipt_projection is append-only: receipts add rows, they never change one';
CREATE TRIGGER asn_receipt_projection_no_delete BEFORE DELETE ON asn_receipt_projection FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'asn_receipt_projection is append-only: receipts add rows, they never change one';
