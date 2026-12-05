import Fastify from 'fastify';
import crypto from 'node:crypto';
import { db } from './db/index.js';

const app = Fastify({ logger: true });

// spec §5.1 统一响应格式
const ok = (data: Record<string, unknown>, request_id = 'req_local') => ({
  code: 0,
  message: 'ok',
  data,
  request_id
});

// 健康检查
app.get('/api/v1/health', async () => {
  return ok({ status: 'healthy', server_time: Date.now() });
});

// 心跳：001 核心链路——真实写入 elder_devices.last_heartbeat
// 鉴权此卡先占位（004 收紧），用 device_uuid 直接匹配演示设备
app.post('/api/v1/elder/heartbeat', async (request) => {
  const body = (request.body ?? {}) as { device_uuid?: string; ads_blocked_delta?: number };
  const serverTime = Date.now();
  const deviceUuid = body.device_uuid ?? 'demo-device-001';

  // 演示用：没有该设备就自动建一条绑定记录（004 会改为真实鉴权）
  const exists = db.prepare('SELECT id FROM elder_devices WHERE id = ?').get(deviceUuid);
  if (!exists) {
    const familyId = 'demo-family-001';
    const f = db.prepare('SELECT id FROM families WHERE id = ?').get(familyId);
    if (!f) {
      db.prepare('INSERT INTO families (id, name, guard_pin, created_at) VALUES (?, ?, ?, ?)')
        .run(familyId, '演示家庭', '1234', serverTime);
    }
    const tokenHash = crypto.createHash('sha256').update(`demo-token-${deviceUuid}`).digest('hex');
    db.prepare(`
      INSERT INTO elder_devices (id, family_id, elder_nickname, device_model, token_hash, created_at)
      VALUES (?, ?, ?, ?, ?, ?)
    `).run(deviceUuid, familyId, '长辈', 'demo', tokenHash, serverTime);
  }

  const delta = Number.isFinite(body.ads_blocked_delta) ? Number(body.ads_blocked_delta) : 0;
  if (delta > 0) {
    db.prepare('UPDATE elder_devices SET ads_blocked_cnt = ads_blocked_cnt + ? WHERE id = ?')
      .run(delta, deviceUuid);
  }
  db.prepare('UPDATE elder_devices SET last_heartbeat = ? WHERE id = ?').run(serverTime, deviceUuid);

  const device = db.prepare('SELECT ads_blocked_cnt FROM elder_devices WHERE id = ?').get(deviceUuid) as { ads_blocked_cnt: number };

  const rule = db.prepare('SELECT version FROM fraud_rules ORDER BY version DESC LIMIT 1').get() as { version: number } | undefined;
  const pendingBills = (db.prepare("SELECT COUNT(*) AS n FROM bill_orders WHERE status = 'PENDING'").get() as { n: number }).n;

  return ok({
    server_time: serverTime,
    latest_rule_version: rule?.version ?? 0,
    pending_bills_count: pendingBills,
    ads_blocked_cnt: device.ads_blocked_cnt
  });
});

const port = Number(process.env.PORT) || 3000;
app.listen({ port, host: '0.0.0.0' }).then((addr) => {
  app.log.info(`Server listening at ${addr}`);
});
