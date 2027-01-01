-- Serial numbers at picking. serial_required: inventory said at release that the reserved balance is kept by serial number.
ALTER TABLE `pick_line` ADD COLUMN `serial_required` TINYINT(1) NOT NULL DEFAULT 0 AFTER `lpn`;

-- pick_serial was not used until now. PICKED: in a tote, not booked out of inventory yet; ISSUED: booked out.
-- open_serial_key is filled while PICKED only: one unit cannot be in two picks, and may be picked again after it came back.
ALTER TABLE `pick_serial`
  MODIFY COLUMN `item_ref` VARCHAR(64) NOT NULL,
  ADD COLUMN `owner_ref` VARCHAR(64) NOT NULL AFTER `item_ref`,
  ADD COLUMN `status` VARCHAR(64) NOT NULL AFTER `serial_number`,
  ADD COLUMN `open_serial_key` VARCHAR(400) GENERATED ALWAYS AS
    (CASE WHEN `status` = 'PICKED' THEN CONCAT(`owner_ref`, '|', `item_ref`, '|', `serial_number`) ELSE NULL END) STORED AFTER `status`,
  ADD UNIQUE KEY `uq_pick_serial_open` (tenant_id, `open_serial_key`);
