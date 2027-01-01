-- What the receiver signed for, as shipping-service reported it with ShipmentDelivered (truck loads; parcels have no delivery report yet).
ALTER TABLE `fulfillment_order`
  ADD COLUMN `delivered_on` DATE NULL AFTER `promise_at`,
  ADD COLUMN `received_by` VARCHAR(200) NULL AFTER `delivered_on`,
  ADD COLUMN `delivery_note` VARCHAR(500) NULL AFTER `received_by`;
