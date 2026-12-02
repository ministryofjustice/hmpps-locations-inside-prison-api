-- MAPA-548: location type changes are now shown in a location's history, so make the stored values consistent.
-- 1. Converting a cell to a non-residential room recorded the type by its code (CELL, ROOM) rather than its description.
-- 2. Other type changes took the new value from the residential or non-residential type lists, which capitalise
--    some descriptions differently from the location type (for example "Holding Area" against "Holding area").
-- Rewrite both as the location type description. Rows whose old and new values are then the same record a PATCH
-- that sent the type the location already had: addHistory never stores a change that changes nothing, and only
-- the mismatched capitalisation let these through, so they are removed rather than shown as false changes.
WITH location_type_description(code, description) AS (VALUES
  ('WING', 'Wing'),
  ('SPUR', 'Spur'),
  ('LANDING', 'Landing'),
  ('CELL', 'Cell'),
  ('ROOM', 'Room'),
  ('HOLDING_AREA', 'Holding area'),
  ('MOVEMENT_AREA', 'Movement area'),
  ('RESIDENTIAL_UNIT', 'Residential unit'),
  ('EXTERNAL_GROUNDS', 'External grounds'),
  ('HOLDING_CELL', 'Holding cell'),
  ('MEDICAL', 'Medical'),
  ('GROUP', 'Group'),
  ('OFFICE', 'Office'),
  ('ADMINISTRATION_AREA', 'Administration area'),
  ('BOOTH', 'Booth'),
  ('BOX', 'Box'),
  ('RETURN_TO_UNIT', 'Return to unit'),
  ('CLASSROOM', 'Classroom'),
  ('TRAINING_AREA', 'Training area'),
  ('TRAINING_ROOM', 'Training room'),
  ('EXERCISE_AREA', 'Exercise area'),
  ('AREA', 'Area'),
  ('SPORTS', 'Sports'),
  ('WORKSHOP', 'Workshop'),
  ('INSIDE_PARTY', 'Inside party'),
  ('OUTSIDE_PARTY', 'Outside party'),
  ('FAITH_AREA', 'Faith area'),
  ('ADJUDICATION_ROOM', 'Adjudication room'),
  ('APPOINTMENTS', 'Appointments'),
  ('VISITS', 'Visits'),
  ('VIDEO_LINK', 'Video link'),
  ('ASSOCIATION', 'Association'),
  ('INTERNAL_GROUNDS', 'Internal grounds'),
  ('INTERVIEW', 'Interview'),
  ('LOCATION', 'Location'),
  ('POSITION', 'Position'),
  ('SHELF', 'Shelf'),
  ('STORE', 'Store'),
  ('TABLE', 'Table')
)
UPDATE location_history h
SET old_value = COALESCE((SELECT t.description FROM location_type_description t
                          WHERE t.code = h.old_value OR lower(t.description) = lower(h.old_value) LIMIT 1), h.old_value),
    new_value = COALESCE((SELECT t.description FROM location_type_description t
                          WHERE t.code = h.new_value OR lower(t.description) = lower(h.new_value) LIMIT 1), h.new_value)
WHERE h.attribute_name = 'LOCATION_TYPE';

DELETE FROM location_history
WHERE attribute_name = 'LOCATION_TYPE'
  AND old_value = new_value;
