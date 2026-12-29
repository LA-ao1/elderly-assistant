import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { buildApp, type ServerContext } from '../src/app';
import { computeSha256 } from '../src/db';
import { ErrorCode } from '../src/middleware/errors';

interface JsonEnvelope<T = Record<string, unknown>> {
  code: number;
  message: string;
  data: T;
  request_id: string;
}

const activeContexts: ServerContext[] = [];
const tempDirs: string[] = [];

async function createTestServer(
  options: Parameters<typeof buildApp>[0] = {},
): Promise<ServerContext> {
  const ctx = await buildApp({
    logger: false,
    ...options,
    config: {
      dbPath: ':memory:',
      jwtSecret: 'test-jwt-secret-key-for-elderly-assistant-suite',
      llmApiKey: '',
      vlmApiKey: '',
      asrApiKey: '',
      sseHeartbeatMs: 25000,
      ...options.config,
    },
    fetchFn: options.fetchFn,
  });
  activeContexts.push(ctx);
  return ctx;
}

afterEach(async () => {
  while (activeContexts.length > 0) {
    const ctx = activeContexts.pop();
    if (ctx) {
      await ctx.app.close();
    }
  }
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir) {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  }
});

async function registerFamily(
  ctx: ServerContext,
  phone: string,
  familyName = '张阿姨的家',
  nickname = '女儿',
  password = 'Password123!',
) {
  const res = await ctx.app.inject({
    method: 'POST',
    url: '/api/v1/auth/register',
    payload: { phone, password, nickname, family_name: familyName },
  });
  expect(res.statusCode).toBe(200);
  const body = res.json<
    JsonEnvelope<{
      family_token: string;
      user: { id: string; family_id: string; phone: string; nickname: string };
      family: { id: string; name: string; guard_pin: string };
    }>
  >();
  expect(body.code).toBe(ErrorCode.OK);
  return body.data;
}

async function bindElder(
  ctx: ServerContext,
  familyToken: string,
  deviceUuid: string,
  elderNickname = '张阿姨',
  deviceModel = 'Xiaomi 14',
) {
  const codeRes = await ctx.app.inject({
    method: 'POST',
    url: '/api/v1/family/bind-code',
    headers: { authorization: `Bearer ${familyToken}` },
    payload: { elder_nickname: elderNickname },
  });
  expect(codeRes.statusCode).toBe(200);
  const codeBody = codeRes.json<
    JsonEnvelope<{ code: string; qr_payload: string; expires_at: number }>
  >();

  const bindRes = await ctx.app.inject({
    method: 'POST',
    url: '/api/v1/elder/bind',
    payload: {
      code: codeBody.data.code,
      device_uuid: deviceUuid,
      device_model: deviceModel,
    },
  });
  expect(bindRes.statusCode).toBe(200);
  const bindBody = bindRes.json<
    JsonEnvelope<{
      elder_device_token: string;
      family_id: string;
      family_name: string;
      elder_nickname: string;
      guard_pin: string;
      emergency_phone: string;
    }>
  >();
  return { code: codeBody.data.code, ...bindBody.data };
}

function buildMultipartAudio(
  filename: string,
  content: Buffer,
  fieldName = 'audio',
  mimeType = 'audio/wav',
) {
  const boundary = '----ElderlyAssistantBoundary7MA4YWxkTrZu0gW';
  const head = Buffer.from(
    `--${boundary}\r\n` +
      `Content-Disposition: form-data; name="${fieldName}"; filename="${filename}"\r\n` +
      `Content-Type: ${mimeType}\r\n\r\n`,
    'utf8',
  );
  const tail = Buffer.from(`\r\n--${boundary}--\r\n`, 'utf8');
  return {
    contentType: `multipart/form-data; boundary=${boundary}`,
    payload: Buffer.concat([head, content, tail]),
  };
}

describe('Elderly Assistant Backend Server', () => {
  it('initializes file-backed SQLite with WAL mode, foreign_keys=ON, all 8 tables, indexes, and seeds', async () => {
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'elderly-db-'));
    tempDirs.push(tmpDir);
    const dbFile = path.join(tmpDir, 'elderly.db');

    const ctx = await createTestServer({ config: { dbPath: dbFile } });

    expect(fs.existsSync(dbFile)).toBe(true);

    const journal = ctx.db.prepare('PRAGMA journal_mode;').get<{ journal_mode: string }>();
    expect(journal?.journal_mode.toLowerCase()).toBe('wal');

    const fk = ctx.db.prepare('PRAGMA foreign_keys;').get<{ foreign_keys: number }>();
    expect(fk?.foreign_keys).toBe(1);

    const tables = ctx.db
      .prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'")
      .all<{ name: string }>()
      .map((r) => r.name)
      .sort();

    expect(tables).toEqual([
      'alert_events',
      'bill_orders',
      'bind_codes',
      'elder_devices',
      'families',
      'family_users',
      'fraud_rules',
      'news_items',
    ]);

    const indexes = ctx.db
      .prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE 'idx_%'")
      .all<{ name: string }>()
      .map((r) => r.name)
      .sort();
    expect(indexes).toEqual(['idx_alerts_family_time', 'idx_bills_family_time']);

    const ruleV1 = ctx.db
      .prepare('SELECT version, rules_json, sha256 FROM fraud_rules WHERE version = 1')
      .get<{ version: number; rules_json: string; sha256: string }>();
    expect(ruleV1).toBeDefined();
    expect(ruleV1?.sha256).toBe(computeSha256(ruleV1!.rules_json));

    const newsCount = ctx.db
      .prepare('SELECT COUNT(1) AS cnt FROM news_items')
      .get<{ cnt: number }>();
    expect(newsCount?.cnt).toBeGreaterThanOrEqual(18);

    const cats = ctx.db
      .prepare('SELECT DISTINCT category FROM news_items')
      .all<{ category: string }>()
      .map((r) => r.category)
      .sort();
    expect(cats).toEqual(['养生', '民生', '防骗']);
  });

  it('exposes /health and /api/v1/health with unified envelope and handles 404/401/400 errors', async () => {
    const ctx = await createTestServer();

    for (const url of ['/health', '/api/v1/health']) {
      const res = await ctx.app.inject({ method: 'GET', url });
      expect(res.statusCode).toBe(200);
      expect(res.headers['x-request-id']).toBeTruthy();
      const body = res.json<JsonEnvelope<{ status: string; db: string; server_time: number }>>();
      expect(body.code).toBe(0);
      expect(body.message).toBe('ok');
      expect(body.data.status).toBe('ok');
      expect(body.data.db).toBe('ok');
      expect(typeof body.data.server_time).toBe('number');
      expect(body.request_id).toMatch(/^req_/);
    }

    const notFound = await ctx.app.inject({ method: 'GET', url: '/api/v1/does-not-exist' });
    expect(notFound.statusCode).toBe(404);
    expect(notFound.json<JsonEnvelope>().code).toBe(ErrorCode.NOT_FOUND);

    const unauth = await ctx.app.inject({ method: 'GET', url: '/api/v1/family/overview' });
    expect(unauth.statusCode).toBe(401);
    expect(unauth.json<JsonEnvelope>().code).toBe(ErrorCode.UNAUTHORIZED);

    const badToken = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/family/overview',
      headers: { authorization: 'Bearer invalid.jwt.token' },
    });
    expect(badToken.statusCode).toBe(401);
    expect(badToken.json<JsonEnvelope>().code).toBe(ErrorCode.UNAUTHORIZED);

    const badBody = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/auth/register',
      payload: { phone: '12', password: '123', nickname: '', family_name: '' },
    });
    expect(badBody.statusCode).toBe(400);
    expect(badBody.json<JsonEnvelope>().code).toBe(ErrorCode.VALIDATION_ERROR);
  });

  it('completes register, login, bind-code, elder bind, heartbeat, overview, guard-pin, and device unbind', async () => {
    const ctx = await createTestServer();

    const reg = await registerFamily(ctx, '13800138000', '王奶奶的家', '儿子');
    expect(reg.family.guard_pin).toBe('1234');

    // Duplicate registration returns 40901
    const dupRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/auth/register',
      payload: {
        phone: '13800138000',
        password: 'Password123!',
        nickname: '儿子',
        family_name: '重复家庭',
      },
    });
    expect(dupRes.statusCode).toBe(409);
    expect(dupRes.json<JsonEnvelope>().code).toBe(ErrorCode.CONFLICT);

    // Password is stored hashed with scrypt, not plaintext
    const storedUser = ctx.db
      .prepare('SELECT password_hash FROM family_users WHERE phone = ?')
      .get<{ password_hash: string }>('13800138000');
    expect(storedUser?.password_hash.startsWith('scrypt$')).toBe(true);
    expect(storedUser?.password_hash).not.toContain('Password123!');

    // Login success & wrong password rejection
    const loginOk = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/auth/login',
      payload: { phone: '13800138000', password: 'Password123!' },
    });
    expect(loginOk.statusCode).toBe(200);
    expect(loginOk.json<JsonEnvelope<{ family_token: string }>>().data.family_token).toBeTruthy();

    const loginFail = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/auth/login',
      payload: { phone: '13800138000', password: 'WrongPassword' },
    });
    expect(loginFail.statusCode).toBe(401);
    expect(loginFail.json<JsonEnvelope>().code).toBe(ErrorCode.UNAUTHORIZED);

    // Bind code generation + Elder bind
    const bound = await bindElder(ctx, reg.family_token, 'dev-uuid-001', '王奶奶', 'Redmi Note 13');
    expect(bound.family_id).toBe(reg.family.id);
    expect(bound.family_name).toBe('王奶奶的家');
    expect(bound.guard_pin).toBe('1234');
    expect(bound.emergency_phone).toBe('13800138000');

    // Verify raw elder_device_token is NOT stored, only SHA-256 hash
    const devRow = ctx.db
      .prepare('SELECT token_hash FROM elder_devices WHERE id = ?')
      .get<{ token_hash: string }>('dev-uuid-001');
    const expectedHash = crypto
      .createHash('sha256')
      .update(bound.elder_device_token, 'utf8')
      .digest('hex');
    expect(devRow?.token_hash).toBe(expectedHash);
    expect(devRow?.token_hash).not.toBe(bound.elder_device_token);

    // Reusing the same bind code is rejected (40901)
    const reuseRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/elder/bind',
      payload: { code: bound.code, device_uuid: 'dev-uuid-002', device_model: 'Huawei' },
    });
    expect(reuseRes.statusCode).toBe(409);
    expect(reuseRes.json<JsonEnvelope>().code).toBe(ErrorCode.CONFLICT);

    // Invalid bind code is rejected (40401)
    const invalidRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/elder/bind',
      payload: { code: '000000', device_uuid: 'dev-uuid-002', device_model: 'Huawei' },
    });
    expect(invalidRes.statusCode).toBe(404);
    expect(invalidRes.json<JsonEnvelope>().code).toBe(ErrorCode.NOT_FOUND);

    // Expired bind code is rejected (40401)
    ctx.db
      .prepare(
        'INSERT INTO bind_codes (code, family_id, elder_nickname, expires_at, used_at) VALUES (?, ?, ?, ?, NULL)',
      )
      .run('999888', reg.family.id, '外公', Date.now() - 5000);
    const expiredRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/elder/bind',
      payload: { code: '999888', device_uuid: 'dev-uuid-003', device_model: 'OPPO' },
    });
    expect(expiredRes.statusCode).toBe(404);
    expect(expiredRes.json<JsonEnvelope>().code).toBe(ErrorCode.NOT_FOUND);

    // Heartbeat updates last_heartbeat and ads_blocked_cnt
    const hbRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/elder/heartbeat',
      headers: { authorization: `Bearer ${bound.elder_device_token}` },
      payload: { ads_blocked_delta: 7 },
    });
    expect(hbRes.statusCode).toBe(200);
    const hbData = hbRes.json<
      JsonEnvelope<{
        server_time: number;
        latest_rule_version: number;
        pending_bills_count: number;
        ads_blocked_cnt: number;
      }>
    >().data;
    expect(hbData.latest_rule_version).toBe(1);
    expect(hbData.pending_bills_count).toBe(0);
    expect(hbData.ads_blocked_cnt).toBe(7);

    // Update guard PIN
    const badPin = await ctx.app.inject({
      method: 'PATCH',
      url: '/api/v1/family/guard-pin',
      headers: { authorization: `Bearer ${reg.family_token}` },
      payload: { guard_pin: '12a4' },
    });
    expect(badPin.statusCode).toBe(400);

    const pinRes = await ctx.app.inject({
      method: 'PATCH',
      url: '/api/v1/family/guard-pin',
      headers: { authorization: `Bearer ${reg.family_token}` },
      payload: { guard_pin: '5678' },
    });
    expect(pinRes.statusCode).toBe(200);
    expect(pinRes.json<JsonEnvelope<{ guard_pin: string }>>().data.guard_pin).toBe('5678');

    // Family overview reflects updated PIN and online device stats
    const ovRes = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/family/overview',
      headers: { authorization: `Bearer ${reg.family_token}` },
    });
    expect(ovRes.statusCode).toBe(200);
    const ovData = ovRes.json<
      JsonEnvelope<{
        family: { guard_pin: string };
        devices: Array<{ id: string; ads_blocked_cnt: number; online: boolean; token_hash?: string }>;
        unread_alerts_count: number;
        pending_bills_count: number;
      }>
    >().data;
    expect(ovData.family.guard_pin).toBe('5678');
    expect(ovData.devices).toHaveLength(1);
    expect(ovData.devices[0].ads_blocked_cnt).toBe(7);
    expect(ovData.devices[0].online).toBe(true);
    expect(ovData.devices[0].token_hash).toBeUndefined();

    // Create an alert & bill, then unbind device (verifying FK cleanup succeeds cleanly)
    await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/alerts',
      headers: { authorization: `Bearer ${bound.elder_device_token}` },
      payload: {
        channel: 'SMS',
        source_app: '短信',
        risk_level: 'HIGH',
        category: '冒充公检法',
        summary: '测试预警',
      },
    });
    await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/bills',
      headers: { authorization: `Bearer ${bound.elder_device_token}` },
      payload: { bill_type: 'WATER', account_no: 'W10086', amount_cents: 4500 },
    });

    const delRes = await ctx.app.inject({
      method: 'DELETE',
      url: '/api/v1/family/devices/dev-uuid-001',
      headers: { authorization: `Bearer ${reg.family_token}` },
    });
    expect(delRes.statusCode).toBe(200);
    expect(delRes.json<JsonEnvelope<{ deleted: boolean }>>().data.deleted).toBe(true);

    // Deleted device token immediately stops working
    const afterDelHb = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/elder/heartbeat',
      headers: { authorization: `Bearer ${bound.elder_device_token}` },
      payload: { ads_blocked_delta: 1 },
    });
    expect(afterDelHb.statusCode).toBe(401);
    expect(afterDelHb.json<JsonEnvelope>().code).toBe(ErrorCode.UNAUTHORIZED);
  });

  it('enforces strict role separation and cross-family isolation (40301)', async () => {
    const ctx = await createTestServer();
    const famA = await registerFamily(ctx, '13900000001', '家庭A', 'A女儿');
    const famB = await registerFamily(ctx, '13900000002', '家庭B', 'B儿子');
    const elderA = await bindElder(ctx, famA.family_token, 'elder-a-001', 'A奶奶');

    // Elder calling Family-only endpoint -> 40301
    const elderCallAlerts = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/alerts',
      headers: { authorization: `Bearer ${elderA.elder_device_token}` },
    });
    expect(elderCallAlerts.statusCode).toBe(403);
    expect(elderCallAlerts.json<JsonEnvelope>().code).toBe(ErrorCode.FORBIDDEN);

    // Family calling Elder-only endpoint -> 40301
    const familyCallHb = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/elder/heartbeat',
      headers: { authorization: `Bearer ${famA.family_token}` },
      payload: { ads_blocked_delta: 1 },
    });
    expect(familyCallHb.statusCode).toBe(403);
    expect(familyCallHb.json<JsonEnvelope>().code).toBe(ErrorCode.FORBIDDEN);

    // Elder A creates an alert and a bill
    const alertRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/alerts',
      headers: { authorization: `Bearer ${elderA.elder_device_token}` },
      payload: {
        channel: 'SCREEN',
        source_app: '微信',
        risk_level: 'HIGH',
        category: '诱导屏幕共享',
        summary: 'A家庭专属高危预警',
      },
    });
    const alertId = alertRes.json<JsonEnvelope<{ alert_id: string }>>().data.alert_id;

    const billRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/bills',
      headers: { authorization: `Bearer ${elderA.elder_device_token}` },
      payload: { bill_type: 'ELECTRICITY', account_no: 'E888888', amount_cents: 12345 },
    });
    const billId = billRes.json<JsonEnvelope<{ bill: { id: string } }>>().data.bill.id;

    // Family B list queries see 0 items from Family A
    const famBAlerts = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/alerts',
      headers: { authorization: `Bearer ${famB.family_token}` },
    });
    expect(famBAlerts.json<JsonEnvelope<{ items: unknown[] }>>().data.items).toHaveLength(0);

    const famBBills = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/bills',
      headers: { authorization: `Bearer ${famB.family_token}` },
    });
    expect(famBBills.json<JsonEnvelope<{ items: unknown[] }>>().data.items).toHaveLength(0);

    // Family B mutating Family A's alert, bill, or device -> 40301
    const crossAck = await ctx.app.inject({
      method: 'PATCH',
      url: `/api/v1/alerts/${alertId}/ack`,
      headers: { authorization: `Bearer ${famB.family_token}` },
    });
    expect(crossAck.statusCode).toBe(403);
    expect(crossAck.json<JsonEnvelope>().code).toBe(ErrorCode.FORBIDDEN);

    const crossBill = await ctx.app.inject({
      method: 'PATCH',
      url: `/api/v1/bills/${billId}/status`,
      headers: { authorization: `Bearer ${famB.family_token}` },
      payload: { status: 'PAID' },
    });
    expect(crossBill.statusCode).toBe(403);
    expect(crossBill.json<JsonEnvelope>().code).toBe(ErrorCode.FORBIDDEN);

    const crossDel = await ctx.app.inject({
      method: 'DELETE',
      url: '/api/v1/family/devices/elder-a-001',
      headers: { authorization: `Bearer ${famB.family_token}` },
    });
    expect(crossDel.statusCode).toBe(403);
    expect(crossDel.json<JsonEnvelope>().code).toBe(ErrorCode.FORBIDDEN);
  });

  it('supports fraud rule hot-updates, fraud review auto-alerting, and alert acknowledgement', async () => {
    const ctx = await createTestServer();
    const fam = await registerFamily(ctx, '13700000001');
    const elder = await bindElder(ctx, fam.family_token, 'elder-fraud-01');

    // Elder pulls v1 when current version=0
    const r0 = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/rules/latest?version=0',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
    });
    expect(r0.statusCode).toBe(200);
    const r0Data = r0.json<
      JsonEnvelope<{ has_update: boolean; version: number; sha256: string; rules: { version: number } }>
    >().data;
    expect(r0Data.has_update).toBe(true);
    expect(r0Data.version).toBe(1);
    expect(r0Data.sha256).toBe(computeSha256(JSON.stringify(r0Data.rules)));

    // Pulling with version=1 returns has_update=false
    const r1 = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/rules/latest?version=1',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
    });
    expect(r1.json<JsonEnvelope<{ has_update: boolean; rules: null }>>().data.has_update).toBe(
      false,
    );

    // Publish rule v2 for hot-update demo
    const pub = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/rules',
      headers: { authorization: `Bearer ${fam.family_token}` },
      payload: {
        blocked_phone_prefixes: ['00', '9521'],
        blocked_phones: ['17012345678'],
        keyword_rules: [
          {
            id: 'kw_demo_v2',
            pattern: '神秘养老补贴|立即领取补贴金',
            score: 75,
            category: '虚假养老补贴',
          },
        ],
        url_patterns: ['http://.*\\.xyz/'],
      },
    });
    expect(pub.statusCode).toBe(200);
    const pubData = pub.json<
      JsonEnvelope<{ version: number; sha256: string; rules: { version: number } }>
    >().data;
    expect(pubData.version).toBe(2);
    expect(pubData.rules.version).toBe(2);
    expect(pubData.sha256).toBe(computeSha256(JSON.stringify(pubData.rules)));

    // Elder checks with version=1 and gets v2
    const r2 = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/rules/latest?version=1',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
    });
    const r2Data = r2.json<JsonEnvelope<{ has_update: boolean; version: number; sha256: string }>>().data;
    expect(r2Data.has_update).toBe(true);
    expect(r2Data.version).toBe(2);
    expect(r2Data.sha256).toBe(pubData.sha256);

    // Fraud review: HIGH risk auto-persists alert
    const highReview = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/fraud/review',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
      payload: {
        channel: 'SMS',
        source_app: '短信',
        masked_content: '警方通知您涉嫌洗钱，请立即把资金转入安全账户接受清查，验证码[CODE]',
        local_score: 70,
        matched_rule_ids: ['kw_police'],
      },
    });
    expect(highReview.statusCode).toBe(200);
    const highData = highReview.json<
      JsonEnvelope<{ is_fraud: boolean; risk_level: string; category: string; alert_id: string }>
    >().data;
    expect(highData.is_fraud).toBe(true);
    expect(highData.risk_level).toBe('HIGH');
    expect(highData.alert_id).toBeTruthy();

    // Fraud review: LOW risk does NOT create alert
    const lowReview = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/fraud/review',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
      payload: {
        channel: 'SCREEN',
        source_app: '微信',
        masked_content: '妈，明天周末我带孩子回家吃午饭。',
        local_score: 10,
        matched_rule_ids: [],
      },
    });
    expect(lowReview.statusCode).toBe(200);
    const lowData = lowReview.json<
      JsonEnvelope<{ is_fraud: boolean; risk_level: string; alert_id: string | null }>
    >().data;
    expect(lowData.is_fraud).toBe(false);
    expect(lowData.risk_level).toBe('LOW');
    expect(lowData.alert_id).toBeNull();

    // Family lists UNREAD alerts and acknowledges it
    const listUnread = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/alerts?status=UNREAD',
      headers: { authorization: `Bearer ${fam.family_token}` },
    });
    const unreadItems = listUnread.json<JsonEnvelope<{ items: Array<{ id: string }> }>>().data.items;
    expect(unreadItems).toHaveLength(1);
    expect(unreadItems[0].id).toBe(highData.alert_id);

    const ackRes = await ctx.app.inject({
      method: 'PATCH',
      url: `/api/v1/alerts/${highData.alert_id}/ack`,
      headers: { authorization: `Bearer ${fam.family_token}` },
    });
    expect(ackRes.statusCode).toBe(200);
    expect(ackRes.json<JsonEnvelope<{ status: string }>>().data.status).toBe('ACKNOWLEDGED');

    const listAfterAck = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/alerts?status=UNREAD',
      headers: { authorization: `Bearer ${fam.family_token}` },
    });
    expect(listAfterAck.json<JsonEnvelope<{ items: unknown[] }>>().data.items).toHaveLength(0);
  });

  it('enforces bill validation and strict PENDING -> PAID | CANCELLED state machine (40901)', async () => {
    const ctx = await createTestServer();
    const fam = await registerFamily(ctx, '13600000001');
    const elder = await bindElder(ctx, fam.family_token, 'elder-bill-01');

    // Invalid amounts rejected
    for (const badAmount of [0, -100, 1000000, 12.5]) {
      const bad = await ctx.app.inject({
        method: 'POST',
        url: '/api/v1/bills',
        headers: { authorization: `Bearer ${elder.elder_device_token}` },
        payload: { bill_type: 'ELECTRICITY', account_no: 'E123456', amount_cents: badAmount },
      });
      expect(bad.statusCode).toBe(400);
      expect(bad.json<JsonEnvelope>().code).toBe(ErrorCode.VALIDATION_ERROR);
    }

    // Create two bills
    const b1Res = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/bills',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
      payload: {
        bill_type: 'ELECTRICITY',
        account_no: 'E90012345',
        amount_cents: 15850,
        elder_note: '这个月电费',
      },
    });
    expect(b1Res.statusCode).toBe(200);
    const b1 = b1Res.json<JsonEnvelope<{ bill: { id: string; status: string } }>>().data.bill;
    expect(b1.status).toBe('PENDING');

    const b2Res = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/bills',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
      payload: { bill_type: 'GAS', account_no: 'G555666', amount_cents: 6600 },
    });
    const b2 = b2Res.json<JsonEnvelope<{ bill: { id: string } }>>().data.bill;

    // Both Elder and Family can query GET /bills
    const elderBills = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/bills?status=PENDING',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
    });
    expect(elderBills.json<JsonEnvelope<{ items: unknown[] }>>().data.items).toHaveLength(2);

    // PENDING -> PAID succeeds
    const payRes = await ctx.app.inject({
      method: 'PATCH',
      url: `/api/v1/bills/${b1.id}/status`,
      headers: { authorization: `Bearer ${fam.family_token}` },
      payload: { status: 'PAID', family_note: '已用支付宝缴清' },
    });
    expect(payRes.statusCode).toBe(200);
    const paidBill = payRes.json<
      JsonEnvelope<{ bill: { status: string; handled_by: string; family_note: string } }>
    >().data.bill;
    expect(paidBill.status).toBe('PAID');
    expect(paidBill.handled_by).toBe(fam.user.id);
    expect(paidBill.family_note).toBe('已用支付宝缴清');

    // PAID -> PAID and PAID -> CANCELLED both return 40901
    const repeatPaid = await ctx.app.inject({
      method: 'PATCH',
      url: `/api/v1/bills/${b1.id}/status`,
      headers: { authorization: `Bearer ${fam.family_token}` },
      payload: { status: 'PAID' },
    });
    expect(repeatPaid.statusCode).toBe(409);
    expect(repeatPaid.json<JsonEnvelope>().code).toBe(ErrorCode.CONFLICT);

    const paidToCancel = await ctx.app.inject({
      method: 'PATCH',
      url: `/api/v1/bills/${b1.id}/status`,
      headers: { authorization: `Bearer ${fam.family_token}` },
      payload: { status: 'CANCELLED' },
    });
    expect(paidToCancel.statusCode).toBe(409);
    expect(paidToCancel.json<JsonEnvelope>().code).toBe(ErrorCode.CONFLICT);

    // PENDING -> CANCELLED succeeds; CANCELLED -> PAID returns 40901
    const cancelRes = await ctx.app.inject({
      method: 'PATCH',
      url: `/api/v1/bills/${b2.id}/status`,
      headers: { authorization: `Bearer ${fam.family_token}` },
      payload: { status: 'CANCELLED', family_note: '户号少写了一位' },
    });
    expect(cancelRes.statusCode).toBe(200);

    const cancelToPaid = await ctx.app.inject({
      method: 'PATCH',
      url: `/api/v1/bills/${b2.id}/status`,
      headers: { authorization: `Bearer ${fam.family_token}` },
      payload: { status: 'PAID' },
    });
    expect(cancelToPaid.statusCode).toBe(409);
    expect(cancelToPaid.json<JsonEnvelope>().code).toBe(ErrorCode.CONFLICT);
  });

  it('serves AI Gateway offline fallbacks (ASR, intent, SoM vision) and maps upstream errors to 50201', async () => {
    const ctx = await createTestServer();
    const fam = await registerFamily(ctx, '13500000001');
    const elder = await bindElder(ctx, fam.family_token, 'elder-ai-01');

    // ASR multipart upload
    const fakeAudio = Buffer.alloc(32000, 1);
    const mp = buildMultipartAudio('wx_scan_voice.wav', fakeAudio);
    const asrRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/asr/recognize',
      headers: {
        authorization: `Bearer ${elder.elder_device_token}`,
        'content-type': mp.contentType,
      },
      payload: mp.payload,
    });
    expect(asrRes.statusCode).toBe(200);
    const asrData = asrRes.json<JsonEnvelope<{ text: string; duration_ms: number }>>().data;
    expect(asrData.text).toContain('扫一扫');
    expect(asrData.duration_ms).toBeGreaterThan(0);

    // Non-multipart ASR request returns 40001
    const badAsr = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/asr/recognize',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
      payload: { audio: 'not-multipart' },
    });
    expect(badAsr.statusCode).toBe(400);
    expect(badAsr.json<JsonEnvelope>().code).toBe(ErrorCode.VALIDATION_ERROR);

    // Guide intent: script match vs fallback
    const intentScript = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/guide/intent',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
      payload: {
        utterance: '我想给孙子发个红包',
        available_scripts: ['wx_red_packet', 'wx_scan', 'wx_video_call', 'hospital_register'],
      },
    });
    expect(intentScript.statusCode).toBe(200);
    expect(intentScript.json<JsonEnvelope<{ mode: string; script_id: string }>>().data).toMatchObject({
      mode: 'SCRIPT',
      script_id: 'wx_red_packet',
    });

    const intentFallback = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/guide/intent',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
      payload: {
        utterance: '帮我把微信字体调大一点',
        available_scripts: ['wx_red_packet', 'wx_scan', 'wx_video_call', 'hospital_register'],
      },
    });
    expect(intentFallback.statusCode).toBe(200);
    expect(
      intentFallback.json<JsonEnvelope<{ mode: string; script_id: null; task_goal: string }>>().data,
    ).toMatchObject({
      mode: 'FALLBACK',
      script_id: null,
      task_goal: '帮我把微信字体调大一点',
    });

    // Guide SoM fallback picks matching mark_id
    const somRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/guide/fallback',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
      payload: {
        task_goal: '把微信字体调大一点',
        step_index: 1,
        step_history: ['点击我'],
        image_base64: 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
        elements: [
          { id: 1, text: '收藏', desc: '', bounds: [0, 100, 1080, 220] },
          { id: 2, text: '朋友圈', desc: '', bounds: [0, 220, 1080, 340] },
          { id: 3, text: '设置', desc: '进入设置', bounds: [0, 460, 1080, 580] },
        ],
      },
    });
    expect(somRes.statusCode).toBe(200);
    const somData = somRes.json<
      JsonEnvelope<{ action: string; mark_id: number; narration: string; confidence: number }>
    >().data;
    expect(somData.action).toBe('CLICK');
    expect(somData.mark_id).toBe(3);
    expect(somData.narration).toContain('设置');
    expect(somData.confidence).toBeGreaterThan(0.5);

    // Live mode upstream failure returns 50201
    const liveCtx = await createTestServer({
      config: {
        llmApiKey: 'sk-test-key',
        vlmApiKey: 'sk-test-key',
        asrApiKey: 'sk-test-key',
      },
      fetchFn: async () => {
        throw new Error('Simulated upstream timeout');
      },
    });
    const liveFam = await registerFamily(liveCtx, '13500000099');
    const liveElder = await bindElder(liveCtx, liveFam.family_token, 'elder-live-err');

    const failFraud = await liveCtx.app.inject({
      method: 'POST',
      url: '/api/v1/fraud/review',
      headers: { authorization: `Bearer ${liveElder.elder_device_token}` },
      payload: {
        channel: 'SMS',
        source_app: '短信',
        masked_content: '可疑短信测试',
        local_score: 55,
      },
    });
    expect(failFraud.statusCode).toBe(502);
    expect(failFraud.json<JsonEnvelope>().code).toBe(ErrorCode.UPSTREAM_AI_ERROR);
  });

  it('delivers real-time SSE events (HEARTBEAT, BIND_SUCCESS, NEW_ALERT, NEW_BILL) with family isolation and supports /family/sync', async () => {
    const ctx = await createTestServer({
      config: { sseHeartbeatMs: 120 },
    });

    const address = await ctx.app.listen({ port: 0, host: '127.0.0.1' });
    const famA = await registerFamily(ctx, '13400000001', '实时推送家A');
    const famB = await registerFamily(ctx, '13400000002', '实时推送家B');

    const controller = new AbortController();
    const sseRes = await fetch(`${address}/api/v1/family/events/stream`, {
      headers: { Authorization: `Bearer ${famA.family_token}` },
      signal: controller.signal,
    });
    expect(sseRes.status).toBe(200);
    expect(sseRes.headers.get('content-type')).toContain('text/event-stream');

    const reader = sseRes.body!.getReader();
    const decoder = new TextDecoder();
    const collectedEvents: Array<{ event: string; data: Record<string, unknown> }> = [];
    let buffer = '';

    const pumpPromise = (async () => {
      try {
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true });
          const frames = buffer.split('\n\n');
          buffer = frames.pop() || '';
          for (const frame of frames) {
            let eventName = '';
            let dataStr = '';
            for (const line of frame.split('\n')) {
              if (line.startsWith('event:')) eventName = line.slice(6).trim();
              if (line.startsWith('data:')) dataStr += line.slice(5).trim();
            }
            if (eventName && dataStr) {
              collectedEvents.push({
                event: eventName,
                data: JSON.parse(dataStr) as Record<string, unknown>,
              });
            }
          }
        }
      } catch {
        // Expected on AbortController abort
      }
    })();

    const syncBefore = Date.now() - 10;

    // Trigger BIND_SUCCESS on Family A + Family B (Family B must NOT leak to Family A)
    const elderA = await bindElder(ctx, famA.family_token, 'sse-elder-a', 'A爷爷');
    const elderB = await bindElder(ctx, famB.family_token, 'sse-elder-b', 'B奶奶');

    // Trigger NEW_ALERT on Family B (should NOT arrive on Family A) and Family A (MUST arrive)
    await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/alerts',
      headers: { authorization: `Bearer ${elderB.elder_device_token}` },
      payload: {
        channel: 'CALL',
        source_app: '电话',
        risk_level: 'HIGH',
        category: '冒充公检法',
        summary: 'B家庭预警绝不能泄露',
      },
    });

    await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/fraud/review',
      headers: { authorization: `Bearer ${elderA.elder_device_token}` },
      payload: {
        channel: 'SCREEN',
        source_app: '微信',
        masked_content: '请下载会议软件开启屏幕共享关闭百万保障扣费',
        local_score: 75,
        matched_rule_ids: ['kw_screen_share', 'kw_kefu_cancel'],
      },
    });

    // Trigger NEW_BILL on Family A
    await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/bills',
      headers: { authorization: `Bearer ${elderA.elder_device_token}` },
      payload: { bill_type: 'ELECTRICITY', account_no: 'E20261229', amount_cents: 8800 },
    });

    // Wait briefly for periodic heartbeat + all events to flush
    await new Promise((r) => setTimeout(r, 320));
    controller.abort();
    await pumpPromise;

    const eventNames = collectedEvents.map((e) => e.event);
    expect(eventNames.filter((n) => n === 'HEARTBEAT').length).toBeGreaterThanOrEqual(2);
    expect(eventNames).toContain('BIND_SUCCESS');
    expect(eventNames).toContain('NEW_ALERT');
    expect(eventNames).toContain('NEW_BILL');

    // Confirm zero cross-family leakage
    const rawDump = JSON.stringify(collectedEvents);
    expect(rawDump).not.toContain('sse-elder-b');
    expect(rawDump).not.toContain('B家庭预警绝不能泄露');

    // Verify GET /api/v1/family/sync?since= returns alerts, bills, devices, server_time
    const syncRes = await ctx.app.inject({
      method: 'GET',
      url: `/api/v1/family/sync?since=${syncBefore}`,
      headers: { authorization: `Bearer ${famA.family_token}` },
    });
    expect(syncRes.statusCode).toBe(200);
    const syncData = syncRes.json<
      JsonEnvelope<{
        alerts: Array<{ family_id: string }>;
        bills: Array<{ family_id: string }>;
        devices: Array<{ id: string }>;
        server_time: number;
      }>
    >().data;
    expect(syncData.alerts).toHaveLength(1);
    expect(syncData.bills).toHaveLength(1);
    expect(syncData.devices).toHaveLength(1);
    expect(syncData.devices[0].id).toBe('sse-elder-a');
    expect(syncData.server_time).toBeGreaterThan(syncBefore);
  });

  it('returns elder-friendly news with category and limit filters', async () => {
    const ctx = await createTestServer();
    const fam = await registerFamily(ctx, '13300000001');
    const elder = await bindElder(ctx, fam.family_token, 'elder-news-01');

    const allRes = await ctx.app.inject({
      method: 'GET',
      url: '/api/v1/news?limit=50',
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
    });
    expect(allRes.statusCode).toBe(200);
    const allItems = allRes.json<JsonEnvelope<{ items: Array<{ category: string }> }>>().data.items;
    expect(allItems.length).toBeGreaterThanOrEqual(18);

    const fraudNewsRes = await ctx.app.inject({
      method: 'GET',
      url: `/api/v1/news?category=${encodeURIComponent('防骗')}&limit=3`,
      headers: { authorization: `Bearer ${elder.elder_device_token}` },
    });
    expect(fraudNewsRes.statusCode).toBe(200);
    const fraudItems = fraudNewsRes.json<JsonEnvelope<{ items: Array<{ category: string }> }>>().data
      .items;
    expect(fraudItems).toHaveLength(3);
    expect(fraudItems.every((i) => i.category === '防骗')).toBe(true);
  });

  it('supports elder device re-binding (lost token recovery) and live OpenAI-compatible VLM/LLM/ASR proxying', async () => {
    const ctx = await createTestServer({
      config: {
        llmApiKey: 'sk-mock-live',
        vlmApiKey: 'sk-mock-live',
        asrApiKey: 'sk-mock-live',
      },
      fetchFn: async (input) => {
        const url = String(input);
        if (url.endsWith('/audio/transcriptions')) {
          return new Response(JSON.stringify({ text: '我想打视频电话', duration: 2.3 }), {
            status: 200,
            headers: { 'content-type': 'application/json' },
          });
        }
        // Return an out-of-range mark_id for VLM so server safely downgrades to CANNOT_HELP
        return new Response(
          JSON.stringify({
            choices: [
              {
                message: {
                  content: JSON.stringify({
                    action: 'CLICK',
                    mark_id: 999,
                    narration: '点击不存在的按钮',
                    confidence: 0.9,
                  }),
                },
              },
            ],
          }),
          { status: 200, headers: { 'content-type': 'application/json' } },
        );
      },
    });

    const fam = await registerFamily(ctx, '13200000001');
    const firstBind = await bindElder(ctx, fam.family_token, 'rebind-dev-01', '李大爷');
    const secondBind = await bindElder(ctx, fam.family_token, 'rebind-dev-01', '李大爷(新)');

    expect(secondBind.elder_device_token).not.toBe(firstBind.elder_device_token);

    // Old token is revoked
    const oldTokenRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/elder/heartbeat',
      headers: { authorization: `Bearer ${firstBind.elder_device_token}` },
      payload: {},
    });
    expect(oldTokenRes.statusCode).toBe(401);

    // New token works
    const newTokenRes = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/elder/heartbeat',
      headers: { authorization: `Bearer ${secondBind.elder_device_token}` },
      payload: { ads_blocked_delta: 2 },
    });
    expect(newTokenRes.statusCode).toBe(200);

    // Live ASR proxy succeeds
    const mp = buildMultipartAudio('voice.wav', Buffer.alloc(1024, 2));
    const liveAsr = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/asr/recognize',
      headers: {
        authorization: `Bearer ${secondBind.elder_device_token}`,
        'content-type': mp.contentType,
      },
      payload: mp.payload,
    });
    expect(liveAsr.statusCode).toBe(200);
    expect(liveAsr.json<JsonEnvelope<{ text: string; duration_ms: number }>>().data).toEqual({
      text: '我想打视频电话',
      duration_ms: 2300,
    });

    // Live VLM returning invalid mark_id (999) safely degrades to CANNOT_HELP
    const badMark = await ctx.app.inject({
      method: 'POST',
      url: '/api/v1/guide/fallback',
      headers: { authorization: `Bearer ${secondBind.elder_device_token}` },
      payload: {
        task_goal: '调大字体',
        step_index: 0,
        image_base64: 'AAAA',
        elements: [{ id: 1, text: '设置' }],
      },
    });
    expect(badMark.statusCode).toBe(200);
    expect(badMark.json<JsonEnvelope<{ action: string; mark_id: null }>>().data).toMatchObject({
      action: 'CANNOT_HELP',
      mark_id: null,
    });
  });
});
