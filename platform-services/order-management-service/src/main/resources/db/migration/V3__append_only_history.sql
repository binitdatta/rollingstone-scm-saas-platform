-- What happened to an order is never rewritten, not even by the service's own database account.
CREATE TRIGGER order_status_history_no_update BEFORE UPDATE ON order_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'order_status_history is append-only';
CREATE TRIGGER order_status_history_no_delete BEFORE DELETE ON order_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'order_status_history is append-only';
CREATE TRIGGER order_revision_no_update BEFORE UPDATE ON order_revision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'order_revision is append-only: a change of a placed order adds a revision';
CREATE TRIGGER order_revision_no_delete BEFORE DELETE ON order_revision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'order_revision is append-only: a change of a placed order adds a revision';
CREATE TRIGGER reservation_event_no_update BEFORE UPDATE ON reservation_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'reservation_event is append-only: inventory confirmations are added, never changed';
CREATE TRIGGER reservation_event_no_delete BEFORE DELETE ON reservation_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'reservation_event is append-only: inventory confirmations are added, never changed';
CREATE TRIGGER fulfillment_event_no_update BEFORE UPDATE ON fulfillment_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'fulfillment_event is append-only';
CREATE TRIGGER fulfillment_event_no_delete BEFORE DELETE ON fulfillment_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'fulfillment_event is append-only';
