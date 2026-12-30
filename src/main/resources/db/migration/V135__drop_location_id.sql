-- The NOMIS location ID has been replaced by location_uuid and is no longer read or written.
ALTER TABLE incident_details
    DROP COLUMN location_id;
ALTER TABLE reported_adjudications
    DROP COLUMN location_id;
ALTER TABLE hearing
    DROP COLUMN location_id;
