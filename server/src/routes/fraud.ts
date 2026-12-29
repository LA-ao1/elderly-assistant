import crypto from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import type { AppConfig } from '../config';
import { computeSha256, type DbAdapter, type FraudRulesPayload } from '../db';
import {
  type AuthenticatedRequest,
  createAuthGuard,
  type ElderActor,
  type FamilyActor,
} from '../middleware/auth';
import { AppError, ErrorCode, parseWithSchema, sendOk } from '../middleware/errors';
import {
  createAlertSchema,
  fraudReviewSchema,
  listAlertsQuerySchema,
  publishRulesBodySchema,
  rulesLatestQuerySchema,
} from '../schemas';
import type { AiService } from '../services/ai';
import type { SseManager } from '../services/sse';

interface FraudRuleRow {
  version: number;
  rules_json: string;
  sha256: string;
  created_at: number;
}

interface AlertEventRow {
  id: string;
  family_id: string;
  device_id: string;
  channel: string;
  source_app: string | null;
  risk_level: string;
  category: string | null;
  summary: string;
  ai_reason: string | null;
  status: string;
  created_at: number;
}

export function registerFraudRoutes(
  app: FastifyInstance,
  db: DbAdapter,
  config: AppConfig,
  sseManager: SseManager,
  aiService: AiService,
): void {
  const elderAuth = createAuthGuard(db, config, ['ELDER']);
  const familyAuth = createAuthGuard(db, config, ['FAMILY']);

  app.get(
    '/api/v1/rules/latest',
    { preHandler: elderAuth },
    async (request, reply) => {
      const query = parseWithSchema(rulesLatestQuerySchema, request.query ?? {});
      const latest = db
        .prepare(
          'SELECT version, rules_json, sha256, created_at FROM fraud_rules ORDER BY version DESC LIMIT 1',
        )
        .get<FraudRuleRow>();

      if (!latest) {
        throw new AppError(ErrorCode.NOT_FOUND, '暂无可用的反诈规则库', 404);
      }

      if (latest.version > query.version) {
        return sendOk(reply, {
          has_update: true,
          version: latest.version,
          sha256: latest.sha256,
          rules: JSON.parse(latest.rules_json) as FraudRulesPayload,
        });
      }

      return sendOk(reply, {
        has_update: false,
        version: latest.version,
        sha256: latest.sha256,
        rules: null,
      });
    },
  );

  app.post(
    '/api/v1/rules',
    { preHandler: familyAuth },
    async (request, reply) => {
      const rulesContent = parseWithSchema(publishRulesBodySchema, request.body);
      const now = Date.now();

      const created = db.transaction(() => {
        const inserted = db
          .prepare('INSERT INTO fraud_rules (rules_json, sha256, created_at) VALUES (?, ?, ?)')
          .run('{}', '', now);
        const version = inserted.lastInsertRowid;

        const payload: FraudRulesPayload = {
          version,
          updated_at: new Date(now).toISOString(),
          blocked_phone_prefixes: rulesContent.blocked_phone_prefixes,
          blocked_phones: rulesContent.blocked_phones,
          keyword_rules: rulesContent.keyword_rules,
          url_patterns: rulesContent.url_patterns,
        };

        const rulesJson = JSON.stringify(payload);
        const sha256 = computeSha256(rulesJson);

        db.prepare('UPDATE fraud_rules SET rules_json = ?, sha256 = ? WHERE version = ?').run(
          rulesJson,
          sha256,
          version,
        );

        return { version, sha256, rules: payload, created_at: now };
      });

      return sendOk(reply, created);
    },
  );

  app.post(
    '/api/v1/fraud/review',
    { preHandler: elderAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as ElderActor;
      const body = parseWithSchema(fraudReviewSchema, request.body);

      const review = await aiService.reviewFraud({
        channel: body.channel,
        source_app: body.source_app,
        masked_content: body.masked_content,
        local_score: body.local_score,
        matched_rule_ids: body.matched_rule_ids,
      });

      let alertId: string | null = null;
      if (review.risk_level === 'MEDIUM' || review.risk_level === 'HIGH') {
        const now = Date.now();
        alertId = crypto.randomUUID();
        const alert: AlertEventRow = {
          id: alertId,
          family_id: actor.family_id,
          device_id: actor.device_id,
          channel: body.channel,
          source_app: body.source_app,
          risk_level: review.risk_level,
          category: review.category,
          summary: review.summary_for_family || body.masked_content.slice(0, 200),
          ai_reason: review.reason_for_elder,
          status: 'UNREAD',
          created_at: now,
        };

        db.prepare(
          `INSERT INTO alert_events (
            id, family_id, device_id, channel, source_app, risk_level, category, summary, ai_reason, status, created_at
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        ).run(
          alert.id,
          alert.family_id,
          alert.device_id,
          alert.channel,
          alert.source_app,
          alert.risk_level,
          alert.category,
          alert.summary,
          alert.ai_reason,
          alert.status,
          alert.created_at,
        );

        sseManager.emit(actor.family_id, 'NEW_ALERT', alert);
      }

      return sendOk(reply, {
        is_fraud: review.is_fraud,
        risk_level: review.risk_level,
        category: review.category,
        reason_for_elder: review.reason_for_elder,
        summary_for_family: review.summary_for_family,
        alert_id: alertId,
      });
    },
  );

  app.post(
    '/api/v1/alerts',
    { preHandler: elderAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as ElderActor;
      const body = parseWithSchema(createAlertSchema, request.body);

      const alertId = crypto.randomUUID();
      const createdAt = body.created_at ?? Date.now();

      const alert: AlertEventRow = {
        id: alertId,
        family_id: actor.family_id,
        device_id: actor.device_id,
        channel: body.channel,
        source_app: body.source_app,
        risk_level: body.risk_level,
        category: body.category,
        summary: body.summary,
        ai_reason: body.ai_reason ?? null,
        status: 'UNREAD',
        created_at: createdAt,
      };

      db.prepare(
        `INSERT INTO alert_events (
          id, family_id, device_id, channel, source_app, risk_level, category, summary, ai_reason, status, created_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).run(
        alert.id,
        alert.family_id,
        alert.device_id,
        alert.channel,
        alert.source_app,
        alert.risk_level,
        alert.category,
        alert.summary,
        alert.ai_reason,
        alert.status,
        alert.created_at,
      );

      sseManager.emit(actor.family_id, 'NEW_ALERT', alert);

      return sendOk(reply, {
        alert_id: alert.id,
        created_at: alert.created_at,
        alert,
      });
    },
  );

  app.get(
    '/api/v1/alerts',
    { preHandler: familyAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      const query = parseWithSchema(listAlertsQuerySchema, request.query ?? {});

      const items = query.status
        ? db
            .prepare(
              `SELECT id, family_id, device_id, channel, source_app, risk_level, category, summary, ai_reason, status, created_at
               FROM alert_events
               WHERE family_id = ? AND status = ?
               ORDER BY created_at DESC
               LIMIT ?`,
            )
            .all<AlertEventRow>(actor.family_id, query.status, query.limit)
        : db
            .prepare(
              `SELECT id, family_id, device_id, channel, source_app, risk_level, category, summary, ai_reason, status, created_at
               FROM alert_events
               WHERE family_id = ?
               ORDER BY created_at DESC
               LIMIT ?`,
            )
            .all<AlertEventRow>(actor.family_id, query.limit);

      return sendOk(reply, { items });
    },
  );

  app.patch(
    '/api/v1/alerts/:id/ack',
    { preHandler: familyAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      const { id } = request.params as { id: string };

      const existing = db
        .prepare('SELECT id, family_id, status FROM alert_events WHERE id = ?')
        .get<{ id: string; family_id: string; status: string }>(id);

      if (!existing) {
        throw new AppError(ErrorCode.NOT_FOUND, '预警事件不存在', 404);
      }
      if (existing.family_id !== actor.family_id) {
        throw new AppError(ErrorCode.FORBIDDEN, '无权操作其他家庭的预警事件', 403);
      }

      db.prepare("UPDATE alert_events SET status = 'ACKNOWLEDGED' WHERE id = ? AND family_id = ?").run(
        id,
        actor.family_id,
      );

      return sendOk(reply, {
        id,
        status: 'ACKNOWLEDGED',
      });
    },
  );
}
