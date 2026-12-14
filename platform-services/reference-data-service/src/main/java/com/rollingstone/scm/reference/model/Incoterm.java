package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** ICC Incoterms rule: who pays for and bears the risk of transport, and where the risk passes. */
@Entity
@Table(name = "incoterm")
public class Incoterm extends CodedEntity {

    public enum TransportScope { ANY, SEA_INLAND_WATERWAY }

    @Column(name = "edition_year", nullable = false, columnDefinition = "smallint unsigned")
    private Integer editionYear;

    @Enumerated(EnumType.STRING)
    @Column(name = "transport_scope", nullable = false)
    private TransportScope transportScope;

    protected Incoterm() {
    }

    public Incoterm(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(int editionYear, TransportScope transportScope) {
        this.editionYear = editionYear;
        this.transportScope = transportScope;
    }

    public int getEditionYear() { return editionYear; }
    public TransportScope getTransportScope() { return transportScope; }

    public interface Repository extends CodedRepository<Incoterm> {
    }
}
