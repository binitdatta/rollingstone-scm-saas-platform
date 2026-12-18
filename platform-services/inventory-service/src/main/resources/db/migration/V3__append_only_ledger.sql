-- The ledger is append-only: a posted transaction and its lines are never changed or deleted, not even by the
-- service's own database account. Mistakes are corrected by a REVERSAL transaction (POST /transactions/{n}/reverse).
CREATE TRIGGER inventory_transaction_no_update BEFORE UPDATE ON inventory_transaction FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'inventory_transaction is append-only: post a reversal instead';
CREATE TRIGGER inventory_transaction_no_delete BEFORE DELETE ON inventory_transaction FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'inventory_transaction is append-only: post a reversal instead';
CREATE TRIGGER inventory_ledger_no_update BEFORE UPDATE ON inventory_ledger FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'inventory_ledger is append-only: post a reversal instead';
CREATE TRIGGER inventory_ledger_no_delete BEFORE DELETE ON inventory_ledger FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'inventory_ledger is append-only: post a reversal instead';
