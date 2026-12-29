import crypto from 'node:crypto';
import type { FastifyRequest, preHandlerHookHandler } from 'fastify';
import jwt, { type SignOptions } from 'jsonwebtoken';
import type { AppConfig } from '../config';
import type { DbAdapter } from '../db';
import { AppError, ErrorCode } from './errors';

export type ActorRole = 'FAMILY' | 'ELDER';

export interface FamilyActor {
  role: 'FAMILY';
  user_id: string;
  family_id: string;
}

export interface ElderActor {
  role: 'ELDER';
  device_id: string;
  family_id: string;
}

export type AuthActor = FamilyActor | ElderActor;

export interface AuthenticatedRequest extends FastifyRequest {
  actor: AuthActor;
  reqId: string;
}

export function hashPassword(password: string): string {
  const salt = crypto.randomBytes(16).toString('hex');
  const derived = crypto.scryptSync(password, salt, 64).toString('hex');
  return `scrypt$${salt}$${derived}`;
}

export function verifyPassword(password: string, storedHash: string): boolean {
  const parts = storedHash.split('$');
  if (parts.length !== 3 || parts[0] !== 'scrypt') {
    return false;
  }
  const [, salt, keyHex] = parts;
  const expected = Buffer.from(keyHex, 'hex');
  const actual = crypto.scryptSync(password, salt, expected.length);
  if (actual.length !== expected.length) {
    return false;
  }
  return crypto.timingSafeEqual(actual, expected);
}

export function generateElderDeviceToken(): string {
  return `eld_${crypto.randomBytes(32).toString('hex')}`;
}

export function hashDeviceToken(rawToken: string): string {
  return crypto.createHash('sha256').update(rawToken, 'utf8').digest('hex');
}

interface FamilyJwtPayload {
  sub: string;
  family_id: string;
  role: 'FAMILY';
}

export function signFamilyToken(userId: string, familyId: string, config: AppConfig): string {
  const payload: FamilyJwtPayload = {
    sub: userId,
    family_id: familyId,
    role: 'FAMILY',
  };
  const options: SignOptions = {
    expiresIn: config.jwtExpiresIn as SignOptions['expiresIn'],
  };
  return jwt.sign(payload, config.jwtSecret, options);
}

function tryVerifyFamilyJwt(
  token: string,
  config: AppConfig,
  db: DbAdapter,
): FamilyActor | null {
  try {
    const decoded = jwt.verify(token, config.jwtSecret) as Partial<FamilyJwtPayload>;
    if (
      decoded.role !== 'FAMILY' ||
      typeof decoded.sub !== 'string' ||
      typeof decoded.family_id !== 'string'
    ) {
      return null;
    }
    const userRow = db
      .prepare('SELECT id, family_id FROM family_users WHERE id = ? AND family_id = ?')
      .get<{ id: string; family_id: string }>(decoded.sub, decoded.family_id);
    if (!userRow) {
      return null;
    }
    return {
      role: 'FAMILY',
      user_id: userRow.id,
      family_id: userRow.family_id,
    };
  } catch {
    return null;
  }
}

function tryVerifyElderToken(token: string, db: DbAdapter): ElderActor | null {
  const tokenHash = hashDeviceToken(token);
  const deviceRow = db
    .prepare('SELECT id, family_id FROM elder_devices WHERE token_hash = ?')
    .get<{ id: string; family_id: string }>(tokenHash);
  if (!deviceRow) {
    return null;
  }
  return {
    role: 'ELDER',
    device_id: deviceRow.id,
    family_id: deviceRow.family_id,
  };
}

function extractBearerToken(
  request: FastifyRequest,
  allowQueryToken: boolean,
): string | null {
  const authHeader = request.headers.authorization;
  if (typeof authHeader === 'string' && authHeader.trim().length > 0) {
    const match = authHeader.match(/^Bearer\s+(.+)$/i);
    if (match && match[1].trim().length > 0) {
      return match[1].trim();
    }
    return null;
  }

  if (allowQueryToken) {
    const query = request.query as Record<string, unknown> | undefined;
    const qToken = query?.token;
    if (typeof qToken === 'string' && qToken.trim().length > 0) {
      return qToken.trim();
    }
  }

  return null;
}

export function createAuthGuard(
  db: DbAdapter,
  config: AppConfig,
  allowedRoles: ActorRole[],
  options: { allowQueryToken?: boolean } = {},
): preHandlerHookHandler {
  return async (request) => {
    const token = extractBearerToken(request, Boolean(options.allowQueryToken));
    if (!token) {
      throw new AppError(ErrorCode.UNAUTHORIZED, '缺少有效的 Authorization Bearer Token', 401);
    }

    let actor: AuthActor | null = tryVerifyFamilyJwt(token, config, db);
    if (!actor) {
      actor = tryVerifyElderToken(token, db);
    }

    if (!actor) {
      throw new AppError(ErrorCode.UNAUTHORIZED, 'Token 无效或已过期', 401);
    }

    if (!allowedRoles.includes(actor.role)) {
      throw new AppError(ErrorCode.FORBIDDEN, '当前角色无权访问该接口', 403);
    }

    (request as AuthenticatedRequest).actor = actor;
  };
}
