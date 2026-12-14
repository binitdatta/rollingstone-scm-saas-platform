-- Audit records are evidence: once written they are never changed or deleted by the running system.
--
-- The schema file says "do not grant UPDATE or DELETE on audit_event or its detail tables to runtime writers".
-- Grants are the first line of defence, but they depend on how each environment's accounts were created (locally
-- the service may even run as root). These triggers make the rule part of the schema itself: every UPDATE or DELETE
-- on an evidence table fails, whoever runs it. Removing them is a DDL change that is itself visible in Flyway history
-- and in the database audit log.
--
-- Archive/purge (SHR-018) will run under a separate, controlled principal after a verified archive and legal-hold
-- check; it will be introduced with its own migration that documents exactly how it is allowed through.

CREATE TRIGGER trg_audit_event_no_update BEFORE UPDATE ON audit_event FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_event is append-only: UPDATE is not allowed';
CREATE TRIGGER trg_audit_event_no_delete BEFORE DELETE ON audit_event FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_event is append-only: DELETE is not allowed';

CREATE TRIGGER trg_audit_http_detail_no_update BEFORE UPDATE ON audit_http_detail FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_http_detail is append-only: UPDATE is not allowed';
CREATE TRIGGER trg_audit_http_detail_no_delete BEFORE DELETE ON audit_http_detail FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_http_detail is append-only: DELETE is not allowed';

CREATE TRIGGER trg_audit_security_detail_no_update BEFORE UPDATE ON audit_security_detail FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_security_detail is append-only: UPDATE is not allowed';
CREATE TRIGGER trg_audit_security_detail_no_delete BEFORE DELETE ON audit_security_detail FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_security_detail is append-only: DELETE is not allowed';

CREATE TRIGGER trg_audit_data_change_no_update BEFORE UPDATE ON audit_data_change FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_data_change is append-only: UPDATE is not allowed';
CREATE TRIGGER trg_audit_data_change_no_delete BEFORE DELETE ON audit_data_change FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_data_change is append-only: DELETE is not allowed';

CREATE TRIGGER trg_audit_ai_detail_no_update BEFORE UPDATE ON audit_ai_detail FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_ai_detail is append-only: UPDATE is not allowed';
CREATE TRIGGER trg_audit_ai_detail_no_delete BEFORE DELETE ON audit_ai_detail FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_ai_detail is append-only: DELETE is not allowed';

CREATE TRIGGER trg_audit_ingestion_receipt_no_update BEFORE UPDATE ON audit_ingestion_receipt FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_ingestion_receipt is append-only: UPDATE is not allowed';
CREATE TRIGGER trg_audit_ingestion_receipt_no_delete BEFORE DELETE ON audit_ingestion_receipt FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_ingestion_receipt is append-only: DELETE is not allowed';
