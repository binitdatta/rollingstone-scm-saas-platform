-- What a run did is never rewritten: its timeline, its status history, the business outcome of its proposals
-- and the index of its checkpoints.
CREATE TRIGGER run_event_no_update BEFORE UPDATE ON run_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'run_event is append-only: the timeline of a run is fixed once written';
CREATE TRIGGER run_event_no_delete BEFORE DELETE ON run_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'run_event is append-only: the timeline of a run is fixed once written';
CREATE TRIGGER run_history_no_update BEFORE UPDATE ON run_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'run_history is append-only';
CREATE TRIGGER run_history_no_delete BEFORE DELETE ON run_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'run_history is append-only';
CREATE TRIGGER business_outcome_no_update BEFORE UPDATE ON business_outcome FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'business_outcome is append-only';
CREATE TRIGGER business_outcome_no_delete BEFORE DELETE ON business_outcome FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'business_outcome is append-only';
CREATE TRIGGER run_checkpoint_no_update BEFORE UPDATE ON run_checkpoint FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'run_checkpoint is append-only';
CREATE TRIGGER run_checkpoint_no_delete BEFORE DELETE ON run_checkpoint FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'run_checkpoint is append-only';
