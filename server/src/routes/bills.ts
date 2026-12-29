import crypto from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import type { AppConfig } from '../config';
import type { DbAdapter } from '../db';
import {
  type AuthenticatedRequest,
  createAuthGuard,
  type ElderActor,
  type FamilyActor,
} from '../middleware/auth';
import { AppError, ErrorCode, parseWithSchema, sendOk } from '../middleware/errors';
import {
  createBillSchema,
  listBillsQuerySchema,
  updateBillStatusSchema,
} from '../schemas';
import type { SseManager } from '../services/sse';

interface BillOrderRow {
  id: string;
  family_id: string;
  device_id: string;
  bill_type: string;
  account_no: string;
  amount_cents: number;
  elder_note: string | null;
  status: string;
  family_note: string | null;
  handled_by: string | null;
  created_at: number;
  updated_at: number;
}

export function registerBillRoutes(
  app: FastifyInstance,
  db: DbAdapter,
  config: AppConfig,
  sseManager: SseManager,
): void {
  const elderAuth = createAuthGuard(db, config, ['ELDER']);
  const familyAuth = createAuthGuard(db, config, ['FAMILY']);
  const bothAuth = createAuthGuard(db, config, ['ELDER', 'FAMILY']);

  app.post(
    '/api/v1/bills',
    { preHandler: elderAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as ElderActor;
      const body = parseWithSchema(createBillSchema, request.body);

      const now = Date.now();
      const bill: BillOrderRow = {
        id: crypto.randomUUID(),
        family_id: actor.family_id,
        device_id: actor.device_id,
        bill_type: body.bill_type,
        account_no: body.account_no,
        amount_cents: body.amount_cents,
        elder_note: body.elder_note ?? null,
        status: 'PENDING',
        family_note: null,
        handled_by: null,
        created_at: now,
        updated_at: now,
      };

      db.prepare(
        `INSERT INTO bill_orders (
          id, family_id, device_id, bill_type, account_no, amount_cents, elder_note, status, family_note, handled_by, created_at, updated_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).run(
        bill.id,
        bill.family_id,
        bill.device_id,
        bill.bill_type,
        bill.account_no,
        bill.amount_cents,
        bill.elder_note,
        bill.status,
        bill.family_note,
        bill.handled_by,
        bill.created_at,
        bill.updated_at,
      );

      sseManager.emit(actor.family_id, 'NEW_BILL', bill);

      return sendOk(reply, { bill });
    },
  );

  app.get(
    '/api/v1/bills',
    { preHandler: bothAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor;
      const query = parseWithSchema(listBillsQuerySchema, request.query ?? {});

      const items = query.status
        ? db
            .prepare(
              `SELECT id, family_id, device_id, bill_type, account_no, amount_cents, elder_note, status, family_note, handled_by, created_at, updated_at
               FROM bill_orders
               WHERE family_id = ? AND status = ?
               ORDER BY created_at DESC
               LIMIT ?`,
            )
            .all<BillOrderRow>(actor.family_id, query.status, query.limit)
        : db
            .prepare(
              `SELECT id, family_id, device_id, bill_type, account_no, amount_cents, elder_note, status, family_note, handled_by, created_at, updated_at
               FROM bill_orders
               WHERE family_id = ?
               ORDER BY created_at DESC
               LIMIT ?`,
            )
            .all<BillOrderRow>(actor.family_id, query.limit);

      return sendOk(reply, { items });
    },
  );

  app.patch(
    '/api/v1/bills/:id/status',
    { preHandler: familyAuth },
    async (request, reply) => {
      const actor = (request as AuthenticatedRequest).actor as FamilyActor;
      const { id } = request.params as { id: string };
      const body = parseWithSchema(updateBillStatusSchema, request.body);

      const existing = db
        .prepare(
          `SELECT id, family_id, device_id, bill_type, account_no, amount_cents, elder_note, status, family_note, handled_by, created_at, updated_at
           FROM bill_orders
           WHERE id = ?`,
        )
        .get<BillOrderRow>(id);

      if (!existing) {
        throw new AppError(ErrorCode.NOT_FOUND, '缴费单不存在', 404);
      }
      if (existing.family_id !== actor.family_id) {
        throw new AppError(ErrorCode.FORBIDDEN, '无权操作其他家庭的缴费单', 403);
      }
      if (existing.status !== 'PENDING') {
        throw new AppError(
          ErrorCode.CONFLICT,
          `缴费单当前状态为 ${existing.status}，无法流转为 ${body.status}`,
          409,
        );
      }

      const now = Date.now();
      const updated = db
        .prepare(
          `UPDATE bill_orders
           SET status = ?, family_note = ?, handled_by = ?, updated_at = ?
           WHERE id = ? AND family_id = ? AND status = 'PENDING'`,
        )
        .run(
          body.status,
          body.family_note ?? null,
          actor.user_id,
          now,
          id,
          actor.family_id,
        );

      if (updated.changes === 0) {
        throw new AppError(ErrorCode.CONFLICT, '缴费单状态已变更，请刷新后重试', 409);
      }

      const bill = db
        .prepare(
          `SELECT id, family_id, device_id, bill_type, account_no, amount_cents, elder_note, status, family_note, handled_by, created_at, updated_at
           FROM bill_orders
           WHERE id = ?`,
        )
        .get<BillOrderRow>(id);

      return sendOk(reply, { bill });
    },
  );
}
