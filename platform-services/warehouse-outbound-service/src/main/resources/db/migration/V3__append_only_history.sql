-- What happened to an outbound order is never rewritten, not even by the service's own database account.
CREATE TRIGGER outbound_status_history_no_update BEFORE UPDATE ON outbound_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'outbound_status_history is append-only';
CREATE TRIGGER outbound_status_history_no_delete BEFORE DELETE ON outbound_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'outbound_status_history is append-only';
CREATE TRIGGER outbound_line_status_history_no_update BEFORE UPDATE ON outbound_line_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'outbound_line_status_history is append-only';
CREATE TRIGGER outbound_line_status_history_no_delete BEFORE DELETE ON outbound_line_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'outbound_line_status_history is append-only';
CREATE TRIGGER shipment_line_projection_no_update BEFORE UPDATE ON shipment_line_projection FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'shipment_line_projection is append-only: a shipment adds rows, it never changes one';
CREATE TRIGGER shipment_line_projection_no_delete BEFORE DELETE ON shipment_line_projection FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'shipment_line_projection is append-only: a shipment adds rows, it never changes one';
