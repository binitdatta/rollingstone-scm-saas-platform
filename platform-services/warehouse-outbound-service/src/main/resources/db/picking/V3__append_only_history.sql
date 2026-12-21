-- What happened to pick work is never rewritten, not even by the service's own database account.
CREATE TRIGGER pick_status_history_no_update BEFORE UPDATE ON pick_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'pick_status_history is append-only';
CREATE TRIGGER pick_status_history_no_delete BEFORE DELETE ON pick_status_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'pick_status_history is append-only';
CREATE TRIGGER pick_handoff_line_no_update BEFORE UPDATE ON pick_handoff_line FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'pick_handoff_line is append-only: a hand-off adds rows, it never changes one';
CREATE TRIGGER pick_handoff_line_no_delete BEFORE DELETE ON pick_handoff_line FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'pick_handoff_line is append-only: a hand-off adds rows, it never changes one';
