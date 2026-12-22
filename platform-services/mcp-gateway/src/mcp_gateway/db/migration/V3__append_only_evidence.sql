-- The evidence of a tool call is never rewritten, not even by the service's own database account: the authorization
-- decision, the result, and the binding of a proposal to the exact action a human will approve.
CREATE TRIGGER authorization_check_no_update BEFORE UPDATE ON authorization_check FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'authorization_check is append-only';
CREATE TRIGGER authorization_check_no_delete BEFORE DELETE ON authorization_check FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'authorization_check is append-only';
CREATE TRIGGER tool_result_no_update BEFORE UPDATE ON tool_result FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'tool_result is append-only';
CREATE TRIGGER tool_result_no_delete BEFORE DELETE ON tool_result FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'tool_result is append-only';
CREATE TRIGGER approval_binding_no_update BEFORE UPDATE ON approval_binding FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_binding is append-only: the approved action is fixed by its hash';
CREATE TRIGGER approval_binding_no_delete BEFORE DELETE ON approval_binding FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_binding is append-only: the approved action is fixed by its hash';
