package com.rollingstone.scm.inventory.engine;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The identity of a balance: facility, owner, item, location, handling unit, lot and stock status. Two receipts of
 * the same thing to the same place add to one balance; anything different (another lot, another pallet, another
 * status) is another balance. Stored as SHA-256 of the parts joined by '|' (empty for no unit / no lot), unique per
 * tenant. The dev seed computes the same value in SQL: {@code UNHEX(SHA2(CONCAT_WS('|', ...), 256))}.
 */
public record StockKey(String facilityRef, long ownerId, String itemRef, String locationRef, Long huId, Long lotId, long statusId) {

    public String canonical() {
        return String.join("|", facilityRef, Long.toString(ownerId), itemRef, locationRef,
                huId == null ? "" : huId.toString(), lotId == null ? "" : lotId.toString(), Long.toString(statusId));
    }

    public byte[] hash() {
        try {
            return MessageDigest.getInstance("SHA-256").digest(canonical().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public String hex() {
        return HexFormat.of().formatHex(hash());
    }

    /** Same place and condition, another location / handling unit (a move). */
    public StockKey at(String location, Long hu) {
        return new StockKey(facilityRef, ownerId, itemRef, location, hu, lotId, statusId);
    }

    /** Same stock in another condition (a status change). */
    public StockKey withStatus(long status) {
        return new StockKey(facilityRef, ownerId, itemRef, locationRef, huId, lotId, status);
    }
}
