-- What the gateway decided and measured is never rewritten, not even by its own database account: the routing
-- decision of each request, the usage the provider reported for each attempt, and the provider's answer.
CREATE TRIGGER routing_decision_no_update BEFORE UPDATE ON routing_decision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'routing_decision is append-only: the model chosen for a request is fixed';
CREATE TRIGGER routing_decision_no_delete BEFORE DELETE ON routing_decision FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'routing_decision is append-only: the model chosen for a request is fixed';
CREATE TRIGGER model_usage_no_update BEFORE UPDATE ON model_usage FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'model_usage is append-only: usage is what the provider reported';
CREATE TRIGGER model_usage_no_delete BEFORE DELETE ON model_usage FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'model_usage is append-only: usage is what the provider reported';
CREATE TRIGGER model_response_no_update BEFORE UPDATE ON model_response FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'model_response is append-only';
CREATE TRIGGER model_response_no_delete BEFORE DELETE ON model_response FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'model_response is append-only';
