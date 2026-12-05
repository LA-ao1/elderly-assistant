import Database from 'better-sqlite3';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

// 数据库文件固定在 server/data/elderly.db
const dataDir = path.resolve(__dirname, '../../data');
const dbPath = path.join(dataDir, 'elderly.db');

import fs from 'node:fs';
fs.mkdirSync(dataDir, { recursive: true });

export const db = new Database(dbPath);

// spec §4 强制要求：WAL 模式 + 外键约束
db.pragma('journal_mode = WAL');
db.pragma('foreign_keys = ON');

// 全量建表（8 张）+ 索引
db.exec(`
CREATE TABLE IF NOT EXISTS families (
  id            TEXT PRIMARY KEY,
  name          TEXT NOT NULL,
  guard_pin     TEXT NOT NULL DEFAULT '1234',
  created_at    INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS family_users (
  id            TEXT PRIMARY KEY,
  family_id     TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  phone         TEXT NOT NULL UNIQUE,
  password_hash TEXT NOT NULL,
  nickname      TEXT NOT NULL,
  created_at    INTEGER NOT NULL
);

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

CREATE TABLE IF NOT EXISTS bind_codes (
  code            TEXT PRIMARY KEY,
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  elder_nickname  TEXT NOT NULL DEFAULT '长辈',
  expires_at      INTEGER NOT NULL,
  used_at         INTEGER
);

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

CREATE TABLE IF NOT EXISTS fraud_rules (
  version         INTEGER PRIMARY KEY AUTOINCREMENT,
  rules_json      TEXT NOT NULL,
  sha256          TEXT NOT NULL,
  created_at      INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS news_items (
  id              TEXT PRIMARY KEY,
  title           TEXT NOT NULL,
  category        TEXT NOT NULL,
  summary         TEXT NOT NULL,
  content         TEXT NOT NULL,
  published_at    INTEGER NOT NULL
);
`);

// ---- Seed 数据（幂等：已存在则跳过）----
import crypto from 'node:crypto';

const now = Date.now();

// 反诈规则 v1：端侧本地初筛用的基础规则集
const seedRules = {
  version: 1,
  rules: [
    { id: 'R001', category: '冒充公检法', keywords: ['检察院', '法院传票', '安全账户', '转账核实'], level: 'HIGH' },
    { id: 'R002', category: '冒充亲友', keywords: ['我是你儿子', '换手机号了', '先汇钱'], level: 'HIGH' },
    { id: 'R003', category: '中奖诈骗', keywords: ['中奖', '领奖', '先交手续费', '税费'], level: 'MEDIUM' },
    { id: 'R004', category: '保健品骗局', keywords: ['免费体检', '神药', '包治百病', '限时优惠'], level: 'MEDIUM' },
    { id: 'R005', category: '养老投资', keywords: ['高回报', '稳赚不赔', '养老公寓', '内部指标'], level: 'HIGH' }
  ]
};
const rulesJson = JSON.stringify(seedRules);
const rulesSha = crypto.createHash('sha256').update(rulesJson).digest('hex');

const ruleExists = db.prepare('SELECT 1 FROM fraud_rules WHERE version = 1').get();
if (!ruleExists) {
  db.prepare('INSERT INTO fraud_rules (version, rules_json, sha256, created_at) VALUES (?, ?, ?, ?)')
    .run(1, rulesJson, rulesSha, now);
}

// 15 条适老新闻（民生 / 防骗 / 养生）
const seedNews = [
  ['民生', '养老金到账查询的几个官方渠道', '不用出门也能查养老金，认准官方渠道，别轻信陌生人发的链接。'],
  ['防骗', '接到"公检法"电话先挂掉', '公检法不会电话办案，更没有"安全账户"，遇到一律挂断并联系儿女。'],
  ['养生', '每天散步三十分钟的好处', '饭后慢走有助于消化和血糖平稳，量力而行，注意保暖。'],
  ['民生', '医保电子凭证怎么激活', '在正规应用商店下载官方 App，按提示刷脸即可，不要给别人验证码。'],
  ['防骗', '免费领鸡蛋的套路要看清', '先小利后推销，专盯老年人掏钱买高价保健品，遇到要拉群的一律不去。'],
  ['养生', '高血压老人的三个饮食提醒', '少盐少油、按时吃药、定期量血压，别信"停药根治"的偏方。'],
  ['民生', '水电费可以在手机上缴', '让儿女帮忙设置好，缴费前一定看清金额，任何密码都不要告诉别人。'],
  ['防骗', '陌生短信里的链接不要点', '中奖、退款、快递异常类短信链接多为钓鱼，删掉最安全。'],
  ['养生', '秋天干燥怎么喝水更健康', '少量多次喝温水，别等口渴再喝，睡前少喝以免起夜。'],
  ['民生', '老年人优待证有哪些用途', '可享公交、公园、就医等优待，具体政策以当地公告为准。'],
  ['防骗', '冒充儿女借钱的电话要核实', '挂断后用自己的号码回拨子女，或直接与家人商量，别急着转账。'],
  ['养生', '保护膝盖的日常小动作', '少爬楼梯、避免久蹲，坐着抬腿锻炼大腿肌肉，疼得厉害及时就医。'],
  ['民生', '社区免费体检怎么预约', '带上身份证到社区服务中心登记，警惕借体检名义的高价推销。'],
  ['防骗', '"养老公寓高回报"别心动', '承诺稳赚不赔的投资多是骗局，钱要放在正规银行，多问儿女一句。'],
  ['养生', '睡不好觉试试这几招', '规律作息、睡前少看手机、下午少喝茶，长期失眠要去正规医院。']
];

const newsCount = (db.prepare('SELECT COUNT(*) AS n FROM news_items').get() as { n: number }).n;
if (newsCount === 0) {
  const insertNews = db.prepare(
    'INSERT INTO news_items (id, title, category, summary, content, published_at) VALUES (?, ?, ?, ?, ?, ?)'
  );
  const insertAll = db.transaction(() => {
    seedNews.forEach(([category, title, summary], i) => {
      const id = `news_${String(i + 1).padStart(3, '0')}`;
      insertNews.run(id, title, category, summary, `${summary}\n\n（本内容为适老科普示例，具体请以官方发布为准。）`, now - i * 86400000);
    });
  });
  insertAll();
}

console.log('[db] 初始化完成：8 张表 + 2 个索引，反诈规则 v1 + 15 条新闻已就绪');
