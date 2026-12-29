import { DbAdapter } from './adapter';

export const SCHEMA_SQL = `
-- 1. 家庭表
CREATE TABLE IF NOT EXISTS families (
  id            TEXT PRIMARY KEY,
  name          TEXT NOT NULL,
  guard_pin     TEXT NOT NULL DEFAULT '1234',
  created_at    INTEGER NOT NULL
);

-- 2. 家人账号表
CREATE TABLE IF NOT EXISTS family_users (
  id            TEXT PRIMARY KEY,
  family_id     TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  phone         TEXT NOT NULL UNIQUE,
  password_hash TEXT NOT NULL,
  nickname      TEXT NOT NULL,
  created_at    INTEGER NOT NULL
);

-- 3. 老人设备绑定表（老人免注册，靠设备 Token 鉴权）
CREATE TABLE IF NOT EXISTS elder_devices (
  id              TEXT PRIMARY KEY,
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  elder_nickname  TEXT NOT NULL DEFAULT '长辈',
  device_model    TEXT,
  token_hash      TEXT NOT NULL UNIQUE,
  last_heartbeat  INTEGER,
  ads_blocked_cnt INTEGER NOT NULL DEFAULT 0,
  created_at      INTEGER NOT NULL
);

-- 4. 一次性扫码绑定码表
CREATE TABLE IF NOT EXISTS bind_codes (
  code            TEXT PRIMARY KEY,
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  elder_nickname  TEXT NOT NULL DEFAULT '长辈',
  expires_at      INTEGER NOT NULL,
  used_at         INTEGER
);

-- 5. 预警事件表
CREATE TABLE IF NOT EXISTS alert_events (
  id              TEXT PRIMARY KEY,
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  device_id       TEXT NOT NULL REFERENCES elder_devices(id),
  channel         TEXT NOT NULL,
  source_app      TEXT,
  risk_level      TEXT NOT NULL,
  category        TEXT,
  summary         TEXT NOT NULL,
  ai_reason       TEXT,
  status          TEXT NOT NULL DEFAULT 'UNREAD',
  created_at      INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_alerts_family_time ON alert_events(family_id, created_at DESC);

-- 6. 生活缴费单表
CREATE TABLE IF NOT EXISTS bill_orders (
  id              TEXT PRIMARY KEY,
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  device_id       TEXT NOT NULL REFERENCES elder_devices(id),
  bill_type       TEXT NOT NULL,
  account_no      TEXT NOT NULL,
  amount_cents    INTEGER NOT NULL,
  elder_note      TEXT,
  status          TEXT NOT NULL DEFAULT 'PENDING',
  family_note     TEXT,
  handled_by      TEXT REFERENCES family_users(id),
  created_at      INTEGER NOT NULL,
  updated_at      INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_bills_family_time ON bill_orders(family_id, created_at DESC);

-- 7. 反诈规则版本表
CREATE TABLE IF NOT EXISTS fraud_rules (
  version         INTEGER PRIMARY KEY AUTOINCREMENT,
  rules_json      TEXT NOT NULL,
  sha256          TEXT NOT NULL,
  created_at      INTEGER NOT NULL
);

-- 8. 适老新闻表（P1）
CREATE TABLE IF NOT EXISTS news_items (
  id              TEXT PRIMARY KEY,
  title           TEXT NOT NULL,
  category        TEXT NOT NULL,
  summary         TEXT NOT NULL,
  content         TEXT NOT NULL,
  published_at    INTEGER NOT NULL
);
`;

export function applySchema(db: DbAdapter): void {
  db.exec('PRAGMA journal_mode = WAL;');
  db.exec('PRAGMA foreign_keys = ON;');
  db.exec(SCHEMA_SQL);
}
