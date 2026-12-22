-- Money evidence is never rewritten: each movement of a reservation, the usage that was rated, the charges and
-- their allocation to budgets, and the alerts raised. Corrections are new rows (usage_correction).
CREATE TRIGGER reservation_event_no_update BEFORE UPDATE ON reservation_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'reservation_event is append-only';
CREATE TRIGGER reservation_event_no_delete BEFORE DELETE ON reservation_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'reservation_event is append-only';
CREATE TRIGGER usage_event_no_update BEFORE UPDATE ON usage_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'usage_event is append-only: usage is corrected with usage_correction';
CREATE TRIGGER usage_event_no_delete BEFORE DELETE ON usage_event FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'usage_event is append-only: usage is corrected with usage_correction';
CREATE TRIGGER usage_component_no_update BEFORE UPDATE ON usage_component FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'usage_component is append-only';
CREATE TRIGGER usage_component_no_delete BEFORE DELETE ON usage_component FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'usage_component is append-only';
CREATE TRIGGER rated_charge_no_update BEFORE UPDATE ON rated_charge FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'rated_charge is append-only: a charge is fixed once rated';
CREATE TRIGGER rated_charge_no_delete BEFORE DELETE ON rated_charge FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'rated_charge is append-only: a charge is fixed once rated';
CREATE TRIGGER charge_commitment_no_update BEFORE UPDATE ON charge_commitment FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'charge_commitment is append-only';
CREATE TRIGGER charge_commitment_no_delete BEFORE DELETE ON charge_commitment FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'charge_commitment is append-only';
CREATE TRIGGER budget_charge_no_update BEFORE UPDATE ON budget_charge FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'budget_charge is append-only';
CREATE TRIGGER budget_charge_no_delete BEFORE DELETE ON budget_charge FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'budget_charge is append-only';
CREATE TRIGGER budget_alert_no_update BEFORE UPDATE ON budget_alert FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'budget_alert is append-only';
CREATE TRIGGER budget_alert_no_delete BEFORE DELETE ON budget_alert FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'budget_alert is append-only';
