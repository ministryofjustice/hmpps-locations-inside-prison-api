-- MAPA-548: location type changes are now shown in a location's history. Converting a cell to a non-residential
-- room recorded the type by its code (for example CELL to ROOM) rather than its description (Cell to Room), as
-- every other type change does. Rewrite those values as descriptions so the history reads the same throughout.
WITH location_type(code, description) AS (VALUES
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
SET old_value = COALESCE((SELECT t.description FROM location_type t WHERE t.code = h.old_value), h.old_value),
    new_value = COALESCE((SELECT t.description FROM location_type t WHERE t.code = h.new_value), h.new_value)
WHERE h.attribute_name = 'LOCATION_TYPE'
  AND (h.old_value IN (SELECT code FROM location_type) OR h.new_value IN (SELECT code FROM location_type));
