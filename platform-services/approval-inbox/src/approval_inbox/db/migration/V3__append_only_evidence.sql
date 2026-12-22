-- The evidence of a human decision is never rewritten, not even by the service's own database account: who decided
-- with which roles, the decision bound to the action hash, the grant to carry out exactly that action and its single
-- use, and the history of every request.
CREATE TRIGGER approval_candidate_no_update BEFORE UPDATE ON approval_candidate FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_candidate is append-only';
CREATE TRIGGER approval_candidate_no_delete BEFORE DELETE ON approval_candidate FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_candidate is append-only';
CREATE TRIGGER approval_decision_no_update BEFORE UPDATE ON approval_decision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_decision is append-only: a decision is bound to the action hash it was made on';
CREATE TRIGGER approval_decision_no_delete BEFORE DELETE ON approval_decision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_decision is append-only: a decision is bound to the action hash it was made on';
CREATE TRIGGER approval_grant_no_update BEFORE UPDATE ON approval_grant FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_grant is append-only: the approved action is fixed by its hash';
CREATE TRIGGER approval_grant_no_delete BEFORE DELETE ON approval_grant FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_grant is append-only: the approved action is fixed by its hash';
CREATE TRIGGER grant_consumption_no_update BEFORE UPDATE ON grant_consumption FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'grant_consumption is append-only: a grant is used once';
CREATE TRIGGER grant_consumption_no_delete BEFORE DELETE ON grant_consumption FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'grant_consumption is append-only: a grant is used once';
CREATE TRIGGER approval_history_no_update BEFORE UPDATE ON approval_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_history is append-only';
CREATE TRIGGER approval_history_no_delete BEFORE DELETE ON approval_history FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_history is append-only';
