-- Local profile only (db/seed-dev). Re-runnable: every insert skips rows that already exist, so edits made through
-- the API survive a re-run. Seeded rows are ACTIVE and have no history/outbox events: they stand for data that existed
-- before this service. The demo tenants were seeded straight into the platform database, so no TenantCreated event
-- exists for them on Kafka; they are registered here.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);


-- ======================================================================== ACME
SET @acme = '7c9e6679-7425-40de-944b-e07fc1f90ae7';
-- vocabularies from the platform template (what TemplateProvisioner would copy)
INSERT INTO `organization_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @acme, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `organization_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `organization_type` x WHERE x.tenant_id = @acme AND x.code = s.code);
INSERT INTO `facility_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @acme, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `facility_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `facility_type` x WHERE x.tenant_id = @acme AND x.code = s.code);
INSERT INTO `capability` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @acme, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `capability` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `capability` x WHERE x.tenant_id = @acme AND x.code = s.code);
INSERT INTO `enterprise` (tenant_id, code, name, description, registration_number, base_currency, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME', 'Acme Corporation', 'Consumer goods group, US and Europe', 'DE-1999-ACME', 'USD', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME');
INSERT INTO `legal_entity` (tenant_id, code, name, description, enterprise_id, registered_name, country_code, tax_identifier_ref, registration_number, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME-US', 'Acme Corporation Inc.', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), 'Acme Corporation Inc.', 'US', 'tax:US-EIN/ACME-US', 'DE-4471102', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `legal_entity` WHERE tenant_id = @acme AND code = 'ACME-US');
INSERT INTO `legal_entity` (tenant_id, code, name, description, enterprise_id, registered_name, country_code, tax_identifier_ref, registration_number, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME-DE', 'Acme Europe GmbH', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), 'Acme Europe GmbH', 'DE', 'tax:DE-VAT/ACME-DE', 'HRB 104233', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `legal_entity` WHERE tenant_id = @acme AND code = 'ACME-DE');
INSERT INTO `organization` (tenant_id, code, name, description, enterprise_id, legal_entity_id, organization_type_id, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME-NA', 'Acme North America', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), (SELECT id FROM (SELECT id FROM `legal_entity` WHERE tenant_id = @acme AND code = 'ACME-US') x), (SELECT id FROM (SELECT id FROM `organization_type` WHERE tenant_id = @acme AND code = 'DIVISION') x), NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA');
INSERT INTO `organization` (tenant_id, code, name, description, enterprise_id, legal_entity_id, organization_type_id, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME-EU', 'Acme Europe', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), (SELECT id FROM (SELECT id FROM `legal_entity` WHERE tenant_id = @acme AND code = 'ACME-DE') x), (SELECT id FROM (SELECT id FROM `organization_type` WHERE tenant_id = @acme AND code = 'DIVISION') x), NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-EU');
INSERT INTO `organization` (tenant_id, code, name, description, enterprise_id, legal_entity_id, organization_type_id, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME-NA-OPS', 'North America Operations', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), (SELECT id FROM (SELECT id FROM `legal_entity` WHERE tenant_id = @acme AND code = 'ACME-US') x), (SELECT id FROM (SELECT id FROM `organization_type` WHERE tenant_id = @acme AND code = 'OPERATIONS') x), (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS');
INSERT INTO `organization` (tenant_id, code, name, description, enterprise_id, legal_entity_id, organization_type_id, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME-NA-SALES', 'North America Sales', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), (SELECT id FROM (SELECT id FROM `legal_entity` WHERE tenant_id = @acme AND code = 'ACME-US') x), (SELECT id FROM (SELECT id FROM `organization_type` WHERE tenant_id = @acme AND code = 'SALES') x), (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-SALES');
INSERT INTO `organization` (tenant_id, code, name, description, enterprise_id, legal_entity_id, organization_type_id, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME-NA-PROC', 'North America Purchasing', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), (SELECT id FROM (SELECT id FROM `legal_entity` WHERE tenant_id = @acme AND code = 'ACME-US') x), (SELECT id FROM (SELECT id FROM `organization_type` WHERE tenant_id = @acme AND code = 'PROCUREMENT') x), (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-PROC');
INSERT INTO `organization` (tenant_id, code, name, description, enterprise_id, legal_entity_id, organization_type_id, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'ACME-EU-OPS', 'Europe Operations', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), (SELECT id FROM (SELECT id FROM `legal_entity` WHERE tenant_id = @acme AND code = 'ACME-DE') x), (SELECT id FROM (SELECT id FROM `organization_type` WHERE tenant_id = @acme AND code = 'OPERATIONS') x), (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-EU') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-EU-OPS');
INSERT INTO `business_unit` (tenant_id, code, name, description, organization_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'BU-NA-GROCERY', 'Grocery North America', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `business_unit` WHERE tenant_id = @acme AND code = 'BU-NA-GROCERY');
INSERT INTO `business_unit` (tenant_id, code, name, description, organization_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'BU-NA-HOME', 'Home & Household North America', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `business_unit` WHERE tenant_id = @acme AND code = 'BU-NA-HOME');
INSERT INTO `business_unit` (tenant_id, code, name, description, organization_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'BU-EU-RETAIL', 'Retail Europe', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-EU') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `business_unit` WHERE tenant_id = @acme AND code = 'BU-EU-RETAIL');
INSERT INTO `cost_center` (tenant_id, code, name, description, business_unit_id, external_finance_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'CC-1000', 'US warehouse operations', NULL, (SELECT id FROM (SELECT id FROM `business_unit` WHERE tenant_id = @acme AND code = 'BU-NA-GROCERY') x), '1000-WHS', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `cost_center` WHERE tenant_id = @acme AND code = 'CC-1000');
INSERT INTO `cost_center` (tenant_id, code, name, description, business_unit_id, external_finance_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'CC-1100', 'US inbound transport', NULL, (SELECT id FROM (SELECT id FROM `business_unit` WHERE tenant_id = @acme AND code = 'BU-NA-GROCERY') x), '1100-TRN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `cost_center` WHERE tenant_id = @acme AND code = 'CC-1100');
INSERT INTO `cost_center` (tenant_id, code, name, description, business_unit_id, external_finance_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'CC-1200', 'US store replenishment', NULL, (SELECT id FROM (SELECT id FROM `business_unit` WHERE tenant_id = @acme AND code = 'BU-NA-HOME') x), '1200-RPL', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `cost_center` WHERE tenant_id = @acme AND code = 'CC-1200');
INSERT INTO `cost_center` (tenant_id, code, name, description, business_unit_id, external_finance_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'CC-2000', 'EU warehouse operations', NULL, (SELECT id FROM (SELECT id FROM `business_unit` WHERE tenant_id = @acme AND code = 'BU-EU-RETAIL') x), '2000-WHS', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `cost_center` WHERE tenant_id = @acme AND code = 'CC-2000');
INSERT INTO `geographic_region` (tenant_id, code, name, description, parent_id, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'NA', 'North America', NULL, NULL, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `geographic_region` WHERE tenant_id = @acme AND code = 'NA');
INSERT INTO `geographic_region` (tenant_id, code, name, description, parent_id, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'US', 'United States', NULL, (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'NA') x), 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US');
INSERT INTO `geographic_region` (tenant_id, code, name, description, parent_id, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'US-MIDWEST', 'US Midwest', NULL, (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US') x), 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US-MIDWEST');
INSERT INTO `geographic_region` (tenant_id, code, name, description, parent_id, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'US-EAST', 'US East', NULL, (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US') x), 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US-EAST');
INSERT INTO `geographic_region` (tenant_id, code, name, description, parent_id, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'US-WEST', 'US West', NULL, (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US') x), 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US-WEST');
INSERT INTO `geographic_region` (tenant_id, code, name, description, parent_id, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'EU', 'Europe', NULL, NULL, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `geographic_region` WHERE tenant_id = @acme AND code = 'EU');
INSERT INTO `geographic_region` (tenant_id, code, name, description, parent_id, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'DE', 'Germany', NULL, (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'EU') x), 'DE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `geographic_region` WHERE tenant_id = @acme AND code = 'DE');
INSERT INTO `facility` (tenant_id, code, name, description, organization_id, facility_type_id, region_id, time_zone, latitude, longitude, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'DC-CHI', 'Chicago Distribution Center', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x), (SELECT id FROM (SELECT id FROM `facility_type` WHERE tenant_id = @acme AND code = 'DC') x), (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US-MIDWEST') x), 'America/Chicago', 41.8781, -87.6298, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI');
INSERT INTO `facility` (tenant_id, code, name, description, organization_id, facility_type_id, region_id, time_zone, latitude, longitude, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'DC-NJ', 'Edison Distribution Center', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x), (SELECT id FROM (SELECT id FROM `facility_type` WHERE tenant_id = @acme AND code = 'DC') x), (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US-EAST') x), 'America/New_York', 40.5187, -74.4121, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ');
INSERT INTO `facility` (tenant_id, code, name, description, organization_id, facility_type_id, region_id, time_zone, latitude, longitude, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'FC-LAX', 'Los Angeles Fulfillment Center', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x), (SELECT id FROM (SELECT id FROM `facility_type` WHERE tenant_id = @acme AND code = 'FULFILLMENT_CENTER') x), (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US-WEST') x), 'America/Los_Angeles', 34.0522, -118.2437, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX');
INSERT INTO `facility` (tenant_id, code, name, description, organization_id, facility_type_id, region_id, time_zone, latitude, longitude, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'STORE-CHI-001', 'Acme Store Chicago Loop', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-SALES') x), (SELECT id FROM (SELECT id FROM `facility_type` WHERE tenant_id = @acme AND code = 'STORE') x), (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US-MIDWEST') x), 'America/Chicago', 41.8836, -87.6324, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001');
INSERT INTO `facility` (tenant_id, code, name, description, organization_id, facility_type_id, region_id, time_zone, latitude, longitude, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'RC-IND', 'Indianapolis Returns Center', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x), (SELECT id FROM (SELECT id FROM `facility_type` WHERE tenant_id = @acme AND code = 'RETURNS_CENTER') x), (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'US-MIDWEST') x), 'America/Indiana/Indianapolis', 39.7684, -86.1581, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND');
INSERT INTO `facility` (tenant_id, code, name, description, organization_id, facility_type_id, region_id, time_zone, latitude, longitude, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'DC-FRA', 'Frankfurt Distribution Center', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-EU-OPS') x), (SELECT id FROM (SELECT id FROM `facility_type` WHERE tenant_id = @acme AND code = 'DC') x), (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @acme AND code = 'DE') x), 'Europe/Berlin', 50.1109, 8.6821, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA');
INSERT INTO `facility_address` (tenant_id, facility_id, address_type, line1, city, subdivision, postal_code, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 'PHYSICAL', '2500 S Damen Ave', 'Chicago', 'US-IL', '60608', 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_address` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND address_type = 'PHYSICAL');
INSERT INTO `facility_address` (tenant_id, facility_id, address_type, line1, city, subdivision, postal_code, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 'PHYSICAL', '300 Raritan Center Pkwy', 'Edison', 'US-NJ', '08837', 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_address` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND address_type = 'PHYSICAL');
INSERT INTO `facility_address` (tenant_id, facility_id, address_type, line1, city, subdivision, postal_code, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 'PHYSICAL', '1200 E 7th St', 'Los Angeles', 'US-CA', '90021', 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_address` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND address_type = 'PHYSICAL');
INSERT INTO `facility_address` (tenant_id, facility_id, address_type, line1, city, subdivision, postal_code, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 'PHYSICAL', '120 S State St', 'Chicago', 'US-IL', '60603', 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_address` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND address_type = 'PHYSICAL');
INSERT INTO `facility_address` (tenant_id, facility_id, address_type, line1, city, subdivision, postal_code, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 'PHYSICAL', '4500 W Raymond St', 'Indianapolis', 'US-IN', '46241', 'US', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_address` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND address_type = 'PHYSICAL');
INSERT INTO `facility_address` (tenant_id, facility_id, address_type, line1, city, subdivision, postal_code, country_code, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 'PHYSICAL', 'Hanauer Landstrasse 300', 'Frankfurt am Main', 'DE-HE', '60314', 'DE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_address` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND address_type = 'PHYSICAL');
INSERT INTO `facility_contact` (tenant_id, facility_id, contact_role, display_name, email, phone, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 'SITE_MANAGER', 'Dana Whitfield', 'dc-chi.manager@acme.example', '+1 312 555 0100', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_contact` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND contact_role = 'SITE_MANAGER');
INSERT INTO `facility_contact` (tenant_id, facility_id, contact_role, display_name, email, phone, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 'DOCK_OFFICE', 'Chicago dock office', 'dc-chi.dock@acme.example', '+1 312 555 0101', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_contact` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND contact_role = 'DOCK_OFFICE');
INSERT INTO `facility_contact` (tenant_id, facility_id, contact_role, display_name, email, phone, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 'SITE_MANAGER', 'Luis Ortega', 'dc-nj.manager@acme.example', '+1 732 555 0110', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_contact` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND contact_role = 'SITE_MANAGER');
INSERT INTO `facility_contact` (tenant_id, facility_id, contact_role, display_name, email, phone, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 'SITE_MANAGER', 'Priya Raman', 'fc-lax.manager@acme.example', '+1 213 555 0120', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_contact` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND contact_role = 'SITE_MANAGER');
INSERT INTO `facility_contact` (tenant_id, facility_id, contact_role, display_name, email, phone, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 'SITE_MANAGER', 'Sam Okafor', 'rc-ind.manager@acme.example', '+1 317 555 0130', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_contact` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND contact_role = 'SITE_MANAGER');
INSERT INTO `facility_contact` (tenant_id, facility_id, contact_role, display_name, email, phone, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 'SITE_MANAGER', 'Jonas Becker', 'dc-fra.leitung@acme.example', '+49 69 555 0140', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_contact` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND contact_role = 'SITE_MANAGER');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 1, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND weekday = 1 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 2, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND weekday = 2 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 3, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND weekday = 3 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 4, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND weekday = 4 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 5, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND weekday = 5 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 6, '08:00', '14:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND weekday = 6 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 1, '06:00', '14:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 1 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 2, '06:00', '14:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 2 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 3, '06:00', '14:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 3 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 4, '06:00', '14:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 4 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 5, '06:00', '14:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 5 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 1, '14:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 1 AND opens_at = '14:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 2, '14:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 2 AND opens_at = '14:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 3, '14:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 3 AND opens_at = '14:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 4, '14:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 4 AND opens_at = '14:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 5, '14:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 5 AND opens_at = '14:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 1, '22:00', '06:00', TRUE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 1 AND opens_at = '22:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 2, '22:00', '06:00', TRUE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 2 AND opens_at = '22:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 3, '22:00', '06:00', TRUE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 3 AND opens_at = '22:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 4, '22:00', '06:00', TRUE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 4 AND opens_at = '22:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 5, '22:00', '06:00', TRUE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND weekday = 5 AND opens_at = '22:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 1, '05:00', '23:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND weekday = 1 AND opens_at = '05:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 2, '05:00', '23:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND weekday = 2 AND opens_at = '05:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 3, '05:00', '23:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND weekday = 3 AND opens_at = '05:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 4, '05:00', '23:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND weekday = 4 AND opens_at = '05:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 5, '05:00', '23:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND weekday = 5 AND opens_at = '05:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 6, '05:00', '23:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND weekday = 6 AND opens_at = '05:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 7, '05:00', '23:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND weekday = 7 AND opens_at = '05:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 1, '08:00', '21:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND weekday = 1 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 2, '08:00', '21:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND weekday = 2 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 3, '08:00', '21:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND weekday = 3 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 4, '08:00', '21:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND weekday = 4 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 5, '08:00', '21:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND weekday = 5 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 6, '08:00', '21:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND weekday = 6 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 7, '10:00', '18:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND weekday = 7 AND opens_at = '10:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 1, '07:00', '17:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND weekday = 1 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 2, '07:00', '17:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND weekday = 2 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 3, '07:00', '17:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND weekday = 3 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 4, '07:00', '17:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND weekday = 4 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 5, '07:00', '17:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND weekday = 5 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 1, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND weekday = 1 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 2, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND weekday = 2 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 3, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND weekday = 3 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 4, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND weekday = 4 AND opens_at = '06:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 5, '06:00', '22:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND weekday = 5 AND opens_at = '06:00');
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'AMBIENT_STORAGE') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'AMBIENT_STORAGE') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'COLD_STORAGE') x), TRUE, '{"minTempC": 2, "maxTempC": 8, "pallets": 1200}', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'COLD_STORAGE') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'CROSS_DOCKING') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'CROSS_DOCKING') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'LTL_SHIPPING') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'LTL_SHIPPING') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'AMBIENT_STORAGE') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'AMBIENT_STORAGE') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'FROZEN_STORAGE') x), TRUE, '{"minTempC": -25, "maxTempC": -18, "pallets": 800}', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'FROZEN_STORAGE') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'HAZMAT') x), TRUE, '{"unClasses": [3, 8, 9]}', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'HAZMAT') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'PICK_PACK') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'PICK_PACK') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'ECOMMERCE_FULFILLMENT') x), TRUE, '{"cutOffLocal": "15:00"}', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'ECOMMERCE_FULFILLMENT') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'PARCEL_SHIPPING') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'PARCEL_SHIPPING') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'RETURNS_PROCESSING') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'RETURNS_PROCESSING') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'AMBIENT_STORAGE') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'AMBIENT_STORAGE') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'BONDED_STORAGE') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @acme AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @acme AND code = 'BONDED_STORAGE') x));
INSERT INTO `facility_relationship` (tenant_id, source_facility_id, target_facility_id, relationship_type, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 'SUPPLIES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_relationship` WHERE tenant_id = @acme AND source_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND target_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND relationship_type = 'SUPPLIES');
INSERT INTO `facility_relationship` (tenant_id, source_facility_id, target_facility_id, relationship_type, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 'SUPPLIES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_relationship` WHERE tenant_id = @acme AND source_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND target_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND relationship_type = 'SUPPLIES');
INSERT INTO `facility_relationship` (tenant_id, source_facility_id, target_facility_id, relationship_type, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 'RETURNS_TO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_relationship` WHERE tenant_id = @acme AND source_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND target_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND relationship_type = 'RETURNS_TO');
INSERT INTO `facility_relationship` (tenant_id, source_facility_id, target_facility_id, relationship_type, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 'RETURNS_TO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_relationship` WHERE tenant_id = @acme AND source_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND target_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND relationship_type = 'RETURNS_TO');
INSERT INTO `facility_relationship` (tenant_id, source_facility_id, target_facility_id, relationship_type, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 'BACKUP', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_relationship` WHERE tenant_id = @acme AND source_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND target_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND relationship_type = 'BACKUP');
INSERT INTO `distribution_network` (tenant_id, code, name, description, enterprise_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'NET-US', 'US distribution network', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US');
INSERT INTO `distribution_network` (tenant_id, code, name, description, enterprise_id, lifecycle_status, created_by, updated_by)
  SELECT @acme, 'NET-EU', 'Europe distribution network', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @acme AND code = 'ACME') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-EU');
INSERT INTO `network_facility` (tenant_id, network_id, facility_id, network_role, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 'HUB', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `network_facility` WHERE tenant_id = @acme AND network_id = (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x));
INSERT INTO `network_facility` (tenant_id, network_id, facility_id, network_role, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 'REGIONAL_DC', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `network_facility` WHERE tenant_id = @acme AND network_id = (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x));
INSERT INTO `network_facility` (tenant_id, network_id, facility_id, network_role, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 'REGIONAL_DC', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `network_facility` WHERE tenant_id = @acme AND network_id = (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x));
INSERT INTO `network_facility` (tenant_id, network_id, facility_id, network_role, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 'STORE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `network_facility` WHERE tenant_id = @acme AND network_id = (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x));
INSERT INTO `network_facility` (tenant_id, network_id, facility_id, network_role, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 'RETURNS_CENTER', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `network_facility` WHERE tenant_id = @acme AND network_id = (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-US') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x));
INSERT INTO `network_facility` (tenant_id, network_id, facility_id, network_role, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-EU') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 'HUB', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `network_facility` WHERE tenant_id = @acme AND network_id = (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @acme AND code = 'NET-EU') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x));
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x), 'OPERATES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @acme AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-CHI') x) AND responsibility = 'OPERATES');
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 'OPERATES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @acme AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND responsibility = 'OPERATES');
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x), 'OPERATES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @acme AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'FC-LAX') x) AND responsibility = 'OPERATES');
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x), 'OPERATES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @acme AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-OPS') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'RC-IND') x) AND responsibility = 'OPERATES');
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-SALES') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x), 'OPERATES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @acme AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-SALES') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'STORE-CHI-001') x) AND responsibility = 'OPERATES');
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-PROC') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x), 'PLANS', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @acme AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-NA-PROC') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-NJ') x) AND responsibility = 'PLANS');
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @acme, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-EU-OPS') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x), 'OPERATES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @acme AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @acme AND code = 'ACME-EU-OPS') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @acme AND code = 'DC-FRA') x) AND responsibility = 'OPERATES');

-- ======================================================================== GLOBEX
SET @globex = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f';
-- vocabularies from the platform template (what TemplateProvisioner would copy)
INSERT INTO `organization_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @globex, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `organization_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `organization_type` x WHERE x.tenant_id = @globex AND x.code = s.code);
INSERT INTO `facility_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @globex, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `facility_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `facility_type` x WHERE x.tenant_id = @globex AND x.code = s.code);
INSERT INTO `capability` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @globex, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `capability` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `capability` x WHERE x.tenant_id = @globex AND x.code = s.code);
INSERT INTO `enterprise` (tenant_id, code, name, description, registration_number, base_currency, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'GLOBEX', 'Globex Corporation', 'Industrial supplies, United Kingdom', 'GB-08812345', 'GBP', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `enterprise` WHERE tenant_id = @globex AND code = 'GLOBEX');
INSERT INTO `legal_entity` (tenant_id, code, name, description, enterprise_id, registered_name, country_code, tax_identifier_ref, registration_number, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'GLX-UK', 'Globex UK Ltd', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @globex AND code = 'GLOBEX') x), 'Globex UK Limited', 'GB', 'tax:GB-VAT/GLX-UK', '08812345', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `legal_entity` WHERE tenant_id = @globex AND code = 'GLX-UK');
INSERT INTO `organization` (tenant_id, code, name, description, enterprise_id, legal_entity_id, organization_type_id, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'GLX-UK', 'Globex United Kingdom', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @globex AND code = 'GLOBEX') x), (SELECT id FROM (SELECT id FROM `legal_entity` WHERE tenant_id = @globex AND code = 'GLX-UK') x), (SELECT id FROM (SELECT id FROM `organization_type` WHERE tenant_id = @globex AND code = 'DIVISION') x), NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK');
INSERT INTO `organization` (tenant_id, code, name, description, enterprise_id, legal_entity_id, organization_type_id, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'GLX-UK-OPS', 'UK Operations', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @globex AND code = 'GLOBEX') x), (SELECT id FROM (SELECT id FROM `legal_entity` WHERE tenant_id = @globex AND code = 'GLX-UK') x), (SELECT id FROM (SELECT id FROM `organization_type` WHERE tenant_id = @globex AND code = 'OPERATIONS') x), (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK-OPS');
INSERT INTO `business_unit` (tenant_id, code, name, description, organization_id, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'BU-UK-INDUSTRIAL', 'Industrial supplies UK', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `business_unit` WHERE tenant_id = @globex AND code = 'BU-UK-INDUSTRIAL');
INSERT INTO `cost_center` (tenant_id, code, name, description, business_unit_id, external_finance_code, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'CC-UK-100', 'UK warehouse operations', NULL, (SELECT id FROM (SELECT id FROM `business_unit` WHERE tenant_id = @globex AND code = 'BU-UK-INDUSTRIAL') x), 'UK100', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `cost_center` WHERE tenant_id = @globex AND code = 'CC-UK-100');
INSERT INTO `geographic_region` (tenant_id, code, name, description, parent_id, country_code, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'UK', 'United Kingdom', NULL, NULL, 'GB', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `geographic_region` WHERE tenant_id = @globex AND code = 'UK');
INSERT INTO `facility` (tenant_id, code, name, description, organization_id, facility_type_id, region_id, time_zone, latitude, longitude, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'DC-MAN', 'Manchester Distribution Center', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK-OPS') x), (SELECT id FROM (SELECT id FROM `facility_type` WHERE tenant_id = @globex AND code = 'DC') x), (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @globex AND code = 'UK') x), 'Europe/London', 53.4808, -2.2426, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN');
INSERT INTO `facility` (tenant_id, code, name, description, organization_id, facility_type_id, region_id, time_zone, latitude, longitude, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'WH-BHM', 'Birmingham Warehouse', NULL, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK-OPS') x), (SELECT id FROM (SELECT id FROM `facility_type` WHERE tenant_id = @globex AND code = 'WAREHOUSE') x), (SELECT id FROM (SELECT id FROM `geographic_region` WHERE tenant_id = @globex AND code = 'UK') x), 'Europe/London', 52.4862, -1.8904, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM');
INSERT INTO `facility_address` (tenant_id, facility_id, address_type, line1, city, subdivision, postal_code, country_code, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 'PHYSICAL', 'Trafford Park Road 1', 'Manchester', NULL, 'M17 1AB', 'GB', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_address` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND address_type = 'PHYSICAL');
INSERT INTO `facility_address` (tenant_id, facility_id, address_type, line1, city, subdivision, postal_code, country_code, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 'PHYSICAL', 'Aston Lane 20', 'Birmingham', NULL, 'B6 4AA', 'GB', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_address` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND address_type = 'PHYSICAL');
INSERT INTO `facility_contact` (tenant_id, facility_id, contact_role, display_name, email, phone, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 'SITE_MANAGER', 'Olivia Hart', 'dc-man.manager@globex.example', '+44 161 555 0150', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_contact` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND contact_role = 'SITE_MANAGER');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 1, '07:00', '19:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND weekday = 1 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 2, '07:00', '19:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND weekday = 2 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 3, '07:00', '19:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND weekday = 3 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 4, '07:00', '19:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND weekday = 4 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 5, '07:00', '19:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND weekday = 5 AND opens_at = '07:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 1, '08:00', '16:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND weekday = 1 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 2, '08:00', '16:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND weekday = 2 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 3, '08:00', '16:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND weekday = 3 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 4, '08:00', '16:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND weekday = 4 AND opens_at = '08:00');
INSERT INTO `facility_operating_hours` (tenant_id, facility_id, weekday, opens_at, closes_at, next_day, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 5, '08:00', '16:00', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_operating_hours` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND weekday = 5 AND opens_at = '08:00');
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @globex AND code = 'AMBIENT_STORAGE') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @globex AND code = 'AMBIENT_STORAGE') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @globex AND code = 'HAZMAT') x), TRUE, '{"unClasses": [2, 3]}', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @globex AND code = 'HAZMAT') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @globex AND code = 'AMBIENT_STORAGE') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @globex AND code = 'AMBIENT_STORAGE') x));
INSERT INTO `facility_capability` (tenant_id, facility_id, capability_id, enabled, configuration, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @globex AND code = 'KITTING') x), TRUE, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_capability` WHERE tenant_id = @globex AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND capability_id = (SELECT id FROM (SELECT id FROM `capability` WHERE tenant_id = @globex AND code = 'KITTING') x));
INSERT INTO `facility_relationship` (tenant_id, source_facility_id, target_facility_id, relationship_type, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 'SUPPLIES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `facility_relationship` WHERE tenant_id = @globex AND source_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND target_facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND relationship_type = 'SUPPLIES');
INSERT INTO `distribution_network` (tenant_id, code, name, description, enterprise_id, lifecycle_status, created_by, updated_by)
  SELECT @globex, 'NET-UK', 'UK network', NULL, (SELECT id FROM (SELECT id FROM `enterprise` WHERE tenant_id = @globex AND code = 'GLOBEX') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `distribution_network` WHERE tenant_id = @globex AND code = 'NET-UK');
INSERT INTO `network_facility` (tenant_id, network_id, facility_id, network_role, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @globex AND code = 'NET-UK') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 'HUB', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `network_facility` WHERE tenant_id = @globex AND network_id = (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @globex AND code = 'NET-UK') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x));
INSERT INTO `network_facility` (tenant_id, network_id, facility_id, network_role, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @globex AND code = 'NET-UK') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 'REGIONAL_DC', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `network_facility` WHERE tenant_id = @globex AND network_id = (SELECT id FROM (SELECT id FROM `distribution_network` WHERE tenant_id = @globex AND code = 'NET-UK') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x));
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK-OPS') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x), 'OPERATES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @globex AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK-OPS') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'DC-MAN') x) AND responsibility = 'OPERATES');
INSERT INTO `organization_facility` (tenant_id, organization_id, facility_id, responsibility, lifecycle_status, created_by, updated_by)
  SELECT @globex, (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK-OPS') x), (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x), 'OPERATES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `organization_facility` WHERE tenant_id = @globex AND organization_id = (SELECT id FROM (SELECT id FROM `organization` WHERE tenant_id = @globex AND code = 'GLX-UK-OPS') x) AND facility_id = (SELECT id FROM (SELECT id FROM `facility` WHERE tenant_id = @globex AND code = 'WH-BHM') x) AND responsibility = 'OPERATES');
