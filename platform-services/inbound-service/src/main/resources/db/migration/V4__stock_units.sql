-- Inventory keeps stock in the item's base unit (EA) and refuses cases (UOM_NOT_BASE). Inbound orders keep the purchase
-- order's unit (CS24) and its conversion; putaway work is planned in stock units, labelled once inventory confirms.
ALTER TABLE `inbound_order_line`
  ADD COLUMN `base_units_per_uom` DECIMAL(20,6) NOT NULL DEFAULT 1 COMMENT 'stock units (the item base unit) in one uom_code, from the PO line' AFTER `uom_code`;
ALTER TABLE `putaway_work`
  ADD COLUMN `uom_code` VARCHAR(64) NULL COMMENT 'the stock (base) unit of planned/confirmed qty; set when inventory confirms the receipt' AFTER `confirmed_qty`;
