-- The return policy agreed with the customer (customer-master) whose days were applied; NULL = the channel's policy alone.
ALTER TABLE `return_authorization` ADD COLUMN `customer_policy_code` VARCHAR(64) NULL AFTER `return_days`;
