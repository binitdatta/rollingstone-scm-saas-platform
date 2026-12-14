package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A list of items offered in a channel (stores, e-commerce ...) for a season or a store format. */
@Entity
@Table(name = "assortment")
public class Assortment extends CodedEntity {

    @Column(name = "channel_ref", nullable = false)
    private String channelRef;

    protected Assortment() {
    }

    public Assortment(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(String channelRef) {
        this.channelRef = channelRef;
    }

    public String getChannelRef() { return channelRef; }

    public interface Repository extends CodedRepository<Assortment> {
    }
}
