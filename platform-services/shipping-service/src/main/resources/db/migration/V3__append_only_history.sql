-- What happened to a shipment is never rewritten, not even by the service's own database account.
CREATE TRIGGER shipment_status_history_no_update BEFORE UPDATE ON shipment_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'shipment_status_history is append-only';
CREATE TRIGGER shipment_status_history_no_delete BEFORE DELETE ON shipment_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'shipment_status_history is append-only';
CREATE TRIGGER ship_confirmation_no_update BEFORE UPDATE ON ship_confirmation FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ship_confirmation is append-only: a shipment is confirmed once (reversals are later, as rows of their own)';
CREATE TRIGGER ship_confirmation_no_delete BEFORE DELETE ON ship_confirmation FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ship_confirmation is append-only: a shipment is confirmed once (reversals are later, as rows of their own)';
