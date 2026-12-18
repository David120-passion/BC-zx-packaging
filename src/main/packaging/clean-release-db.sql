PRAGMA secure_delete = ON;

-- Let the packaged app use its PLC and scale defaults.
DELETE FROM app_config
WHERE cfg_key IN ('plc.host', 'scale.profiles.json', 'scale.active', 'scale.port');

-- DbInitializer recreates the empty tables when the app starts.
DROP TABLE IF EXISTS vision_exception;
DROP TABLE IF EXISTS vision_pending;
