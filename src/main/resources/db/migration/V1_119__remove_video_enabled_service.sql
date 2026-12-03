-- MAPB-1208: remove the VIDEO_ENABLED service type.
--
-- VIDEO_ENABLED (shown as "Video enabled") was added by MAPB-539 as a DPS-only label for rooms that can host any
-- kind of video meeting. No service ever used it: Book a video link uses VIDEO_LINK and Official Visits uses
-- OFFICIAL_VISITS. The value is removed from the ServiceType enum in the same change, and a service_usage row still
-- holding it could not be loaded, so any that exist are removed here first.
--
-- Each removal is recorded in location_history under one linked transaction per prison, exactly as the application
-- records a service being taken off a location, so it shows in the location's history, and the location is marked as
-- updated. Times are London local time, matching what the application writes. Services are not held in NOMIS, so
-- there is nothing to re-sync.
-- If no location has the service, this changes nothing.

CREATE TEMP TABLE _video_enabled_services AS
SELECT su.id AS service_usage_id,
       su.location_id,
       l.prison_id
FROM service_usage su
         JOIN location l ON l.id = su.location_id
WHERE su.service_type = 'VIDEO_ENABLED';

CREATE TEMP TABLE _mapb_1208_transaction AS
SELECT gen_random_uuid() AS id, prison_id
FROM (SELECT DISTINCT prison_id FROM _video_enabled_services) prisons;

INSERT INTO linked_transaction (id, prison_id, transaction_type, transaction_detail, transaction_invoked_by, tx_start_time, tx_end_time)
SELECT t.id,
       t.prison_id,
       'LOCATION_UPDATE_NON_RESI',
       'MAPB-1208: removed the unused Video enabled service',
       'LOCATIONS_INSIDE_PRISON_API',
       now() AT TIME ZONE 'Europe/London',
       now() AT TIME ZONE 'Europe/London'
FROM _mapb_1208_transaction t;

INSERT INTO location_history (location_id, attribute_name, old_value, new_value, amended_by, amended_date, linked_transaction_id)
SELECT v.location_id,
       'USED_BY_SERVICE',
       'Video enabled',
       NULL,
       'LOCATIONS_INSIDE_PRISON_API',
       now() AT TIME ZONE 'Europe/London',
       t.id
FROM _video_enabled_services v
         JOIN _mapb_1208_transaction t ON t.prison_id = v.prison_id;

UPDATE location l
SET updated_by   = 'LOCATIONS_INSIDE_PRISON_API',
    when_updated = now() AT TIME ZONE 'Europe/London'
FROM (SELECT DISTINCT location_id FROM _video_enabled_services) v
WHERE l.id = v.location_id;

DELETE
FROM service_usage su
    USING _video_enabled_services v
WHERE su.id = v.service_usage_id;

DROP TABLE _mapb_1208_transaction;
DROP TABLE _video_enabled_services;
