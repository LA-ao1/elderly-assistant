import crypto from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import type { AppConfig } from '../config';
import type { DbAdapter } from '../db';
import {
  type AuthenticatedRequest,
  createAuthGuard,
  type ElderActor,
  type FamilyActor,
  generateElderDeviceToken,
  hashDeviceToken,
} from '../middleware/auth';
import { AppError, ErrorCode, parseWithSchema, sendOk } from '../middleware/errors';
import {
  bindCodeSchema,
  elderBindSchema,
  elderHeartbeatSchema,
  guardPinSchema,
  syncQuerySchema,
} from '../schemas';
import type { SseManager } from '../services/sse';

const BIND_CODE_TTL_MS = 15 * 60 * 1000;
const DEVICE_ONLINE_THRESHOLD_MS = 120 * 1000;

interface BindCodeRow {
  code: string;
  family_id: string;
  elder_nickname: string;
  expires_at: number;
  used_at: number | null;
}

interface FamilyRow {
  id: string;
  name: string;
  guard_pin: string;
  created_at: number;
}

interface DeviceRow {
  id: string;
  family_id: string;
  elder_nickname: string;
  device_model: string | null;
  last_heartbeat: number | null;
  ads_blocked_cnt: number;
  created_at: number;
}

function generateSixDigitCode(): string {
  return String(crypto.randomInt(100000, 1000000));
}

function formatDevice(row: DeviceRow, now: number) {
  return {
    id: row.id,
    family_id: row.family_id,
    elder_nickname: row.elder_nickname,
    device_model: row.device_model,
    last_heartbeat: row.last_heartbeat,
    ads_blocked_cnt: row.ads_blocked_cnt,
    online: row.last_heartbeat !== null && now - row.last_heartbeat <= DEVICE_ONLINE_THRESHOLD_MS,
    created_at: row.created_at,
  };
}

export function registerFamilyRoutes(
  app: FastifyInstance,
  db: DbAdapter,
  config: AppConfig,
  sseManager: SseManager,
): void {
  const familyAuth = createAuthGuard(db, config, ['FAMILY']);
  const familySseAuth = createAuthGuard(db, config, ['FAMILY'], { allowQueryToken: true });
  const elderAuth = createAuthGuard(db, config, ['ELDER']);

  app.post(
    '/api/v1/family/bind-code',
    { preHandler: familyAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      const body = parseWithSchema(bindCodeSchema, request.body ?? {});

      const now = Date.now();
      const expiresAt = now + BIND_CODE_TTL_MS;

      let code = '';
      for (let attempt = 0; attempt < 15; attempt += 1) {
        const candidate = generateSixDigitCode();
        const exists = db
          .prepare('SELECT code FROM bind_codes WHERE code = ?')
          .get<{ code: string }>(candidate);
        if (!exists) {
          code = candidate;
          break;
        }
      }

      if (!code) {
        throw new AppError(ErrorCode.INTERNAL_ERROR, '生成绑定码失败，请重试', 500);
      }

      db.prepare(
        'INSERT INTO bind_codes (code, family_id, elder_nickname, expires_at, used_at) VALUES (?, ?, ?, ?, NULL)',
      ).run(code, actor.family_id, body.elder_nickname, expiresAt);

      const qrPayload = JSON.stringify({
        type: 'elderly_bind',
        code,
        family_id: actor.family_id,
        elder_nickname: body.elder_nickname,
        expires_at: expiresAt,
      });

      return sendOk(reply, {
        code,
        qr_payload: qrPayload,
        elder_nickname: body.elder_nickname,
        expires_at: expiresAt,
      });
    },
  );

  app.post('/api/v1/elder/bind', async (request, reply) => {
    const body = parseWithSchema(elderBindSchema, request.body);
    const normalizedCode = body.code.trim().toUpperCase();
    const now = Date.now();

    const bindResult = db.transaction(() => {
      const codeRow = db
        .prepare(
          'SELECT code, family_id, elder_nickname, expires_at, used_at FROM bind_codes WHERE code = ?',
        )
        .get<BindCodeRow>(normalizedCode);

      if (!codeRow) {
        throw new AppError(ErrorCode.NOT_FOUND, '绑定码无效', 404);
      }
      if (codeRow.used_at !== null) {
        throw new AppError(ErrorCode.CONFLICT, '绑定码已被使用', 409);
      }
      if (codeRow.expires_at <= now) {
        throw new AppError(ErrorCode.NOT_FOUND, '绑定码已过期，请重新生成', 404);
      }

      const consumed = db
        .prepare(
          'UPDATE bind_codes SET used_at = ? WHERE code = ? AND used_at IS NULL AND expires_at > ?',
        )
        .run(now, normalizedCode, now);
      if (consumed.changes === 0) {
        throw new AppError(ErrorCode.CONFLICT, '绑定码已被使用或已过期', 409);
      }

      const family = db
        .prepare('SELECT id, name, guard_pin, created_at FROM families WHERE id = ?')
        .get<FamilyRow>(codeRow.family_id);
      if (!family) {
        throw new AppError(ErrorCode.NOT_FOUND, '家庭不存在', 404);
      }

      const emergencyRow = db
        .prepare(
          'SELECT phone FROM family_users WHERE family_id = ? ORDER BY created_at ASC LIMIT 1',
        )
        .get<{ phone: string }>(family.id);

      const rawToken = generateElderDeviceToken();
      const tokenHash = hashDeviceToken(rawToken);

      db.prepare(
        `INSERT INTO elder_devices (
          id, family_id, elder_nickname, device_model, token_hash, last_heartbeat, ads_blocked_cnt, created_at
        ) VALUES (?, ?, ?, ?, ?, ?, 0, ?)
        ON CONFLICT(id) DO UPDATE SET
          family_id = excluded.family_id,
          elder_nickname = excluded.elder_nickname,
          device_model = excluded.device_model,
          token_hash = excluded.token_hash,
          last_heartbeat = excluded.last_heartbeat`,
      ).run(
        body.device_uuid,
        family.id,
        codeRow.elder_nickname,
        body.device_model,
        tokenHash,
        now,
        now,
      );

      return {
        elder_device_token: rawToken,
        family_id: family.id,
        family_name: family.name,
        elder_nickname: codeRow.elder_nickname,
        guard_pin: family.guard_pin,
        emergency_phone: emergencyRow?.phone ?? '',
        device_id: body.device_uuid,
        device_model: body.device_model,
      };
    });

    sseManager.emit(bindResult.family_id, 'BIND_SUCCESS', {
      device_id: bindResult.device_id,
      elder_nickname: bindResult.elder_nickname,
      device_model: bindResult.device_model,
      bound_at: now,
    });

    return sendOk(reply, {
      elder_device_token: bindResult.elder_device_token,
      family_id: bindResult.family_id,
      family_name: bindResult.family_name,
      elder_nickname: bindResult.elder_nickname,
      guard_pin: bindResult.guard_pin,
      emergency_phone: bindResult.emergency_phone,
    });
  });

  app.post(
    '/api/v1/elder/heartbeat',
    { preHandler: elderAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as ElderActor;
      const body = parseWithSchema(elderHeartbeatSchema, request.body ?? {});
      const now = Date.now();

      db.prepare(
        `UPDATE elder_devices
         SET last_heartbeat = ?, ads_blocked_cnt = ads_blocked_cnt + ?
         WHERE id = ? AND family_id = ?`,
      ).run(now, body.ads_blocked_delta, actor.device_id, actor.family_id);

      const device = db
        .prepare('SELECT ads_blocked_cnt FROM elder_devices WHERE id = ?')
        .get<{ ads_blocked_cnt: number }>(actor.device_id);

      const latestRule = db
        .prepare('SELECT MAX(version) AS max_ver FROM fraud_rules')
        .get<{ max_ver: number | null }>();

      const pendingBills = db
        .prepare(
          "SELECT COUNT(1) AS cnt FROM bill_orders WHERE family_id = ? AND status = 'PENDING'",
        )
        .get<{ cnt: number }>(actor.family_id);

      return sendOk(reply, {
        server_time: now,
        latest_rule_version: latestRule?.max_ver ?? 1,
        pending_bills_count: pendingBills?.cnt ?? 0,
        ads_blocked_cnt: device?.ads_blocked_cnt ?? 0,
      });
    },
  );

  app.get(
    '/api/v1/family/overview',
    { preHandler: familyAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      const now = Date.now();

      const family = db
        .prepare('SELECT id, name, guard_pin, created_at FROM families WHERE id = ?')
        .get<FamilyRow>(actor.family_id);
      if (!family) {
        throw new AppError(ErrorCode.NOT_FOUND, '家庭不存在', 404);
      }

      const deviceRows = db
        .prepare(
          `SELECT id, family_id, elder_nickname, device_model, last_heartbeat, ads_blocked_cnt, created_at
           FROM elder_devices
           WHERE family_id = ?
           ORDER BY created_at DESC`,
        )
        .all<DeviceRow>(actor.family_id);

      const unreadAlerts = db
        .prepare(
          "SELECT COUNT(1) AS cnt FROM alert_events WHERE family_id = ? AND status = 'UNREAD'",
        )
        .get<{ cnt: number }>(actor.family_id);

      const pendingBills = db
        .prepare(
          "SELECT COUNT(1) AS cnt FROM bill_orders WHERE family_id = ? AND status = 'PENDING'",
        )
        .get<{ cnt: number }>(actor.family_id);

      return sendOk(reply, {
        family,
        devices: deviceRows.map((d) => formatDevice(d, now)),
        unread_alerts_count: unreadAlerts?.cnt ?? 0,
        pending_bills_count: pendingBills?.cnt ?? 0,
      });
    },
  );

  app.patch(
    '/api/v1/family/guard-pin',
    { preHandler: familyAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      const body = parseWithSchema(guardPinSchema, request.body);

      const updated = db
        .prepare('UPDATE families SET guard_pin = ? WHERE id = ?')
        .run(body.guard_pin, actor.family_id);
      if (updated.changes === 0) {
        throw new AppError(ErrorCode.NOT_FOUND, '家庭不存在', 404);
      }

      return sendOk(reply, {
        family_id: actor.family_id,
        guard_pin: body.guard_pin,
      });
    },
  );

  app.delete(
    '/api/v1/family/devices/:id',
    { preHandler: familyAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      const { id } = request.params as { id: string };

      const existing = db
        .prepare('SELECT id, family_id FROM elder_devices WHERE id = ?')
        .get<{ id: string; family_id: string }>(id);
      if (!existing) {
        throw new AppError(ErrorCode.NOT_FOUND, '设备不存在', 404);
      }
      if (existing.family_id !== actor.family_id) {
        throw new AppError(ErrorCode.FORBIDDEN, '无权操作其他家庭的设备', 403);
      }

      db.transaction(() => {
        db.prepare('DELETE FROM alert_events WHERE device_id = ? AND family_id = ?').run(
          id,
          actor.family_id,
        );
        db.prepare('DELETE FROM bill_orders WHERE device_id = ? AND family_id = ?').run(
          id,
          actor.family_id,
        );
        db.prepare('DELETE FROM elder_devices WHERE id = ? AND family_id = ?').run(
          id,
          actor.family_id,
        );
      });

      return sendOk(reply, {
        id,
        deleted: true,
      });
    },
  );

  app.get(
    '/api/v1/family/events/stream',
    { preHandler: familySseAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      sseManager.addClient(actor.family_id, reply);
    },
  );

  app.get(
    '/api/v1/family/sync',
    { preHandler: familyAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      const query = parseWithSchema(syncQuerySchema, request.query ?? {});
      const now = Date.now();

      const alerts = db
        .prepare(
          `SELECT id, family_id, device_id, channel, source_app, risk_level, category, summary, ai_reason, status, created_at
           FROM alert_events
           WHERE family_id = ? AND created_at > ?
           ORDER BY created_at DESC`,
        )
        .all(actor.family_id, query.since);

      const bills = db
        .prepare(
          `SELECT id, family_id, device_id, bill_type, account_no, amount_cents, elder_note, status, family_note, handled_by, created_at, updated_at
           FROM bill_orders
           WHERE family_id = ? AND updated_at > ?
           ORDER BY updated_at DESC`,
        )
        .all(actor.family_id, query.since);

      const deviceRows = db
        .prepare(
          `SELECT id, family_id, elder_nickname, device_model, last_heartbeat, ads_blocked_cnt, created_at
           FROM elder_devices
           WHERE family_id = ?
           ORDER BY created_at DESC`,
        )
        .all<DeviceRow>(actor.family_id);

      return sendOk(reply, {
        alerts,
        bills,
        devices: deviceRows.map((d) => formatDevice(d, now)),
        server_time: now,
      });
    },
  );
}
