CREATE TABLE IF NOT EXISTS native_devices (
  id TEXT PRIMARY KEY,
  owner TEXT NOT NULL,
  user_name TEXT NOT NULL,
  label TEXT NOT NULL,
  public_key TEXT NOT NULL,
  key_hash TEXT NOT NULL,
  created INTEGER NOT NULL,
  last_used INTEGER NOT NULL,
  UNIQUE(owner, key_hash)
);
CREATE INDEX IF NOT EXISTS native_devices_owner ON native_devices(owner);
CREATE TABLE IF NOT EXISTS native_challenges (
  nonce TEXT PRIMARY KEY,
  device_id TEXT NOT NULL,
  expires INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS native_challenges_expiry ON native_challenges(expires);
CREATE INDEX IF NOT EXISTS native_challenges_device ON native_challenges(device_id);
