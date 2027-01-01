-- What happened to a load is never rewritten, not even by the service's own database account.
CREATE TRIGGER load_status_history_no_update BEFORE UPDATE ON load_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'load_status_history is append-only';
CREATE TRIGGER load_status_history_no_delete BEFORE DELETE ON load_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'load_status_history is append-only';
CREATE TRIGGER tracking_event_no_update BEFORE UPDATE ON tracking_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'tracking_event is append-only: what the carrier reported stands';
CREATE TRIGGER tracking_event_no_delete BEFORE DELETE ON tracking_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'tracking_event is append-only: what the carrier reported stands';
CREATE TRIGGER proof_of_delivery_no_update BEFORE UPDATE ON proof_of_delivery FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'proof_of_delivery is append-only: a signed delivery stands';
CREATE TRIGGER proof_of_delivery_no_delete BEFORE DELETE ON proof_of_delivery FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'proof_of_delivery is append-only: a signed delivery stands';
CREATE TRIGGER pod_shipment_no_update BEFORE UPDATE ON pod_shipment FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'pod_shipment is append-only: what the receiver counted stands';
CREATE TRIGGER pod_shipment_no_delete BEFORE DELETE ON pod_shipment FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'pod_shipment is append-only: what the receiver counted stands';
