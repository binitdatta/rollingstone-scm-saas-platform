-- What happened to a wave is never rewritten, not even by the service's own database account.
CREATE TRIGGER wave_state_history_no_update BEFORE UPDATE ON wave_state_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'wave_state_history is append-only';
CREATE TRIGGER wave_state_history_no_delete BEFORE DELETE ON wave_state_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'wave_state_history is append-only';
CREATE TRIGGER wave_revision_no_update BEFORE UPDATE ON wave_revision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'wave_revision is append-only: a changed plan is a new revision';
CREATE TRIGGER wave_revision_no_delete BEFORE DELETE ON wave_revision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'wave_revision is append-only: a changed plan is a new revision';
