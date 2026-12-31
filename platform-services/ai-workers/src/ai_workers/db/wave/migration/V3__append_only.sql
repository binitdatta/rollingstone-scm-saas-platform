-- What the source said, what the AI employee saw, each step of a case and its result are never rewritten.
CREATE TRIGGER case_observation_no_update BEFORE UPDATE ON case_observation FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'case_observation is append-only: kept as received';
CREATE TRIGGER case_observation_no_delete BEFORE DELETE ON case_observation FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'case_observation is append-only: kept as received';
CREATE TRIGGER case_evidence_no_update BEFORE UPDATE ON case_evidence FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'case_evidence is append-only: what the AI employee saw';
CREATE TRIGGER case_evidence_no_delete BEFORE DELETE ON case_evidence FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'case_evidence is append-only: what the AI employee saw';
CREATE TRIGGER case_history_no_update BEFORE UPDATE ON case_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'case_history is append-only: the steps of a case';
CREATE TRIGGER case_history_no_delete BEFORE DELETE ON case_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'case_history is append-only: the steps of a case';
CREATE TRIGGER business_outcome_no_update BEFORE UPDATE ON business_outcome FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'business_outcome is append-only: the result as confirmed';
CREATE TRIGGER business_outcome_no_delete BEFORE DELETE ON business_outcome FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'business_outcome is append-only: the result as confirmed';
