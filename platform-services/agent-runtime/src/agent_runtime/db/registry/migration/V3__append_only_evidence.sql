-- The governance trail of the AI employees is never rewritten: every review of a version, every deployment
-- change and every health observation stays as it was recorded.
CREATE TRIGGER agent_review_no_update BEFORE UPDATE ON agent_review FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'agent_review is append-only';
CREATE TRIGGER agent_review_no_delete BEFORE DELETE ON agent_review FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'agent_review is append-only';
CREATE TRIGGER deployment_history_no_update BEFORE UPDATE ON deployment_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'deployment_history is append-only';
CREATE TRIGGER deployment_history_no_delete BEFORE DELETE ON deployment_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'deployment_history is append-only';
CREATE TRIGGER agent_health_no_update BEFORE UPDATE ON agent_health FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'agent_health is append-only';
CREATE TRIGGER agent_health_no_delete BEFORE DELETE ON agent_health FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'agent_health is append-only';
