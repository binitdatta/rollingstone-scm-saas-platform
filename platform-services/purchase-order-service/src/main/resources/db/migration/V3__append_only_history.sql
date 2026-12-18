-- What happened to an order is never rewritten, not even by the service's own database account:
--   po_status_history: every status change, who and why;
--   po_revision: what was sent to the supplier at each issue (snapshot and its SHA-256);
--   po_receipt_event: every receipt, reversal and return reported by receiving. A wrong receipt is corrected by a
--   REVERSAL event, never by changing the receipt.
CREATE TRIGGER po_status_history_no_update BEFORE UPDATE ON po_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'po_status_history is append-only';
CREATE TRIGGER po_status_history_no_delete BEFORE DELETE ON po_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'po_status_history is append-only';
CREATE TRIGGER po_revision_no_update BEFORE UPDATE ON po_revision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'po_revision is append-only: an issued revision is what the supplier received';
CREATE TRIGGER po_revision_no_delete BEFORE DELETE ON po_revision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'po_revision is append-only: an issued revision is what the supplier received';
CREATE TRIGGER po_receipt_event_no_update BEFORE UPDATE ON po_receipt_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'po_receipt_event is append-only: record a REVERSAL instead';
CREATE TRIGGER po_receipt_event_no_delete BEFORE DELETE ON po_receipt_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'po_receipt_event is append-only: record a REVERSAL instead';
