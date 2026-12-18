package com.rollingstone.scm.inventory.stock;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * One request to change stock, as it arrived: which kind (RECEIVE, MOVE, ALLOCATE ...), from which system, under
 * which reference (an ASN, an order line, a count task) and a hash of the request. Every transaction points at the
 * command that caused it, so a ledger line can always be traced back to who asked for it and why.
 */
@Entity
@Table(name = "inventory_command")
public class InventoryCommand extends GovernedEntity {

    public static final String COMMITTED = "COMMITTED";

    @Column(name = "command_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] commandId;

    @Column(name = "command_type", nullable = false, updatable = false, length = 64)
    private String commandType;

    @Column(name = "source_system", nullable = false, updatable = false, length = 64)
    private String sourceSystem;

    @Column(name = "source_reference", nullable = false, updatable = false, length = 200)
    private String sourceReference;

    @Column(name = "request_hash", nullable = false, updatable = false, columnDefinition = "binary(32)", length = 32)
    private byte[] requestHash;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "committed_at")
    private Instant committedAt;

    protected InventoryCommand() {
    }

    public InventoryCommand(String tenantId, byte[] commandId, String commandType, String sourceSystem, String sourceReference,
                            byte[] requestHash, Instant committedAt) {
        super(tenantId);
        this.commandId = commandId;
        this.commandType = commandType;
        this.sourceSystem = sourceSystem;
        this.sourceReference = sourceReference;
        this.requestHash = requestHash;
        this.status = COMMITTED;
        this.committedAt = committedAt;
    }

    public byte[] getCommandId() { return commandId; }
    public String getCommandType() { return commandType; }
    public String getSourceSystem() { return sourceSystem; }
    public String getSourceReference() { return sourceReference; }
    public String getStatus() { return status; }
    public Instant getCommittedAt() { return committedAt; }

    public interface Repository extends GovernedRepository<InventoryCommand> {
        Optional<InventoryCommand> findByTenantIdAndCommandId(String tenantId, byte[] commandId);
    }
}
