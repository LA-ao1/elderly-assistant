import crypto from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import type { AppConfig } from '../config';
import type { DbAdapter } from '../db';
import { hashPassword, signFamilyToken, verifyPassword } from '../middleware/auth';
import { AppError, ErrorCode, parseWithSchema, sendOk } from '../middleware/errors';
import { loginSchema, registerSchema } from '../schemas';

interface FamilyRow {
  id: string;
  name: string;
  guard_pin: string;
  created_at: number;
}

interface FamilyUserRow {
  id: string;
  family_id: string;
  phone: string;
  password_hash: string;
  nickname: string;
  created_at: number;
}

export function registerAuthRoutes(
  app: FastifyInstance,
  db: DbAdapter,
  config: AppConfig,
): void {
  app.post('/api/v1/auth/register', async (request, reply) => {
    const body = parseWithSchema(registerSchema, request.body);

    const existing = db
      .prepare('SELECT id FROM family_users WHERE phone = ?')
      .get<{ id: string }>(body.phone);
    if (existing) {
      throw new AppError(ErrorCode.CONFLICT, '该手机号已注册', 409);
    }

    const now = Date.now();
    const familyId = crypto.randomUUID();
    const userId = crypto.randomUUID();
    const passwordHash = hashPassword(body.password);

    db.transaction(() => {
      db.prepare(
        'INSERT INTO families (id, name, guard_pin, created_at) VALUES (?, ?, ?, ?)',
      ).run(familyId, body.family_name, '1234', now);

      db.prepare(
        'INSERT INTO family_users (id, family_id, phone, password_hash, nickname, created_at) VALUES (?, ?, ?, ?, ?, ?)',
      ).run(userId, familyId, body.phone, passwordHash, body.nickname, now);
    });

    const familyToken = signFamilyToken(userId, familyId, config);

    return sendOk(reply, {
      family_token: familyToken,
      user: {
        id: userId,
        family_id: familyId,
        phone: body.phone,
        nickname: body.nickname,
        created_at: now,
      },
      family: {
        id: familyId,
        name: body.family_name,
        guard_pin: '1234',
        created_at: now,
      },
    });
  });

  app.post('/api/v1/auth/login', async (request, reply) => {
    const body = parseWithSchema(loginSchema, request.body);

    const user = db
      .prepare(
        'SELECT id, family_id, phone, password_hash, nickname, created_at FROM family_users WHERE phone = ?',
      )
      .get<FamilyUserRow>(body.phone);

    if (!user || !verifyPassword(body.password, user.password_hash)) {
      throw new AppError(ErrorCode.UNAUTHORIZED, '手机号或密码错误', 401);
    }

    const family = db
      .prepare('SELECT id, name, guard_pin, created_at FROM families WHERE id = ?')
      .get<FamilyRow>(user.family_id);

    if (!family) {
      throw new AppError(ErrorCode.NOT_FOUND, '所属家庭不存在', 404);
    }

    const familyToken = signFamilyToken(user.id, family.id, config);

    return sendOk(reply, {
      family_token: familyToken,
      user: {
        id: user.id,
        family_id: user.family_id,
        phone: user.phone,
        nickname: user.nickname,
        created_at: user.created_at,
      },
      family: {
        id: family.id,
        name: family.name,
        guard_pin: family.guard_pin,
        created_at: family.created_at,
      },
    });
  });
}
