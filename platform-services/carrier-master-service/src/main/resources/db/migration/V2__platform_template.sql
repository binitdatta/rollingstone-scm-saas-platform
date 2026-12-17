-- Platform template: the equipment types and accessorial types every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add their own afterwards.
-- Payload and cube are typical North American / ISO values; a tenant edits them to its carriers' real equipment.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `carrier_equipment_type` (tenant_id, code, name, description, max_payload_kg, max_cube_m3, temperature_controlled, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'DRY_VAN_53', '53'' dry van', 'Enclosed trailer for general freight; 26 pallet positions', 20000, 110, 0, 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'REEFER_53', '53'' reefer', 'Temperature-controlled trailer, -25 to +25 °C', 19500, 100, 1, 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'FLATBED_48', '48'' flatbed', 'Open deck for steel, lumber and machinery; loaded from the side or above', 21000, 75, 0, 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'BOX_TRUCK_26', '26'' box truck', 'Straight truck for city and residential deliveries, usually with a liftgate', 4500, 45, 0, 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CONTAINER_40HC', '40'' high-cube container', 'ISO container on a chassis or rail car; ocean and intermodal', 26500, 76, 0, 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PARCEL_VAN', 'Parcel van', 'Step van for small-package pick-up and delivery', 1500, 15, 0, 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)');
INSERT INTO `accessorial_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'LIFTGATE', 'Liftgate', 'Lowering freight to the ground where there is no dock', 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'RESIDENTIAL', 'Residential delivery', 'Delivery to a home or a business run from a home', 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'INSIDE_DELIVERY', 'Inside delivery', 'Bringing freight beyond the door or dock, e.g. to a room', 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'APPOINTMENT', 'Delivery appointment', 'Delivery in an agreed time slot, or a call ahead', 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'DETENTION', 'Detention', 'Waiting at pick-up or delivery beyond the free time, usually per hour', 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'HAZMAT', 'Hazardous materials', 'Handling and paperwork for dangerous goods', 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'LIMITED_ACCESS', 'Limited access', 'Schools, construction sites, military bases, farms ...', 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'REDELIVERY', 'Redelivery', 'A second attempt after the first one failed', 'ACTIVE', 'system:carrier-template (V2)', 'system:carrier-template (V2)');
