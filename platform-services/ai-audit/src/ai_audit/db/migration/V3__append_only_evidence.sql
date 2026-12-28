-- AI evidence is never rewritten, not even by the service's own database account: each event as received, what it
-- says about a model call, a tool call, a policy decision, an approval or a business effect, its place in the hash
-- chain, the anchors and every integrity check with its issues. Someone who removes these triggers and edits a row
-- is caught by Verify: the content hash, the chain or an anchor no longer matches.
CREATE TRIGGER audit_event_no_update BEFORE UPDATE ON audit_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_event is append-only: evidence is kept as received';
CREATE TRIGGER audit_event_no_delete BEFORE DELETE ON audit_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_event is append-only: evidence is kept as received';
CREATE TRIGGER model_event_no_update BEFORE UPDATE ON model_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'model_event is append-only';
CREATE TRIGGER model_event_no_delete BEFORE DELETE ON model_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'model_event is append-only';
CREATE TRIGGER tool_event_no_update BEFORE UPDATE ON tool_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'tool_event is append-only';
CREATE TRIGGER tool_event_no_delete BEFORE DELETE ON tool_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'tool_event is append-only';
CREATE TRIGGER policy_event_no_update BEFORE UPDATE ON policy_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'policy_event is append-only';
CREATE TRIGGER policy_event_no_delete BEFORE DELETE ON policy_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'policy_event is append-only';
CREATE TRIGGER approval_event_no_update BEFORE UPDATE ON approval_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_event is append-only';
CREATE TRIGGER approval_event_no_delete BEFORE DELETE ON approval_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'approval_event is append-only';
CREATE TRIGGER business_effect_no_update BEFORE UPDATE ON business_effect FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'business_effect is append-only';
CREATE TRIGGER business_effect_no_delete BEFORE DELETE ON business_effect FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'business_effect is append-only';
CREATE TRIGGER chain_entry_no_update BEFORE UPDATE ON chain_entry FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'chain_entry is append-only: the hash chain is only extended';
CREATE TRIGGER chain_entry_no_delete BEFORE DELETE ON chain_entry FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'chain_entry is append-only: the hash chain is only extended';
CREATE TRIGGER chain_anchor_no_update BEFORE UPDATE ON chain_anchor FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'chain_anchor is append-only';
CREATE TRIGGER chain_anchor_no_delete BEFORE DELETE ON chain_anchor FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'chain_anchor is append-only';
CREATE TRIGGER integrity_check_no_update BEFORE UPDATE ON integrity_check FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'integrity_check is append-only';
CREATE TRIGGER integrity_check_no_delete BEFORE DELETE ON integrity_check FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'integrity_check is append-only';
CREATE TRIGGER integrity_issue_no_update BEFORE UPDATE ON integrity_issue FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'integrity_issue is append-only';
CREATE TRIGGER integrity_issue_no_delete BEFORE DELETE ON integrity_issue FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'integrity_issue is append-only';
