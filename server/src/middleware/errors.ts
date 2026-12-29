import crypto from 'node:crypto';
import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';
import { type ZodTypeAny, ZodError, type z } from 'zod';

export enum ErrorCode {
  OK = 0,
  VALIDATION_ERROR = 40001,
  UNAUTHORIZED = 40101,
  FORBIDDEN = 40301,
  NOT_FOUND = 40401,
  CONFLICT = 40901,
  INTERNAL_ERROR = 50001,
  UPSTREAM_AI_ERROR = 50201,
}

export interface ApiEnvelope<T = unknown> {
  code: number;
  message: string;
  data: T;
  request_id: string;
}

export class AppError extends Error {
  public readonly code: ErrorCode;
  public readonly httpStatus: number;
  public readonly details?: unknown;

  constructor(code: ErrorCode, message: string, httpStatus?: number, details?: unknown) {
    super(message);
    this.name = 'AppError';
    this.code = code;
    this.httpStatus = httpStatus ?? defaultHttpStatusForCode(code);
    this.details = details;
  }
}

export function defaultHttpStatusForCode(code: ErrorCode): number {
  switch (code) {
    case ErrorCode.OK:
      return 200;
    case ErrorCode.VALIDATION_ERROR:
      return 400;
    case ErrorCode.UNAUTHORIZED:
      return 401;
    case ErrorCode.FORBIDDEN:
      return 403;
    case ErrorCode.NOT_FOUND:
      return 404;
    case ErrorCode.CONFLICT:
      return 409;
    case ErrorCode.UPSTREAM_AI_ERROR:
      return 502;
    case ErrorCode.INTERNAL_ERROR:
    default:
      return 500;
  }
}

export function generateRequestId(): string {
  const now = new Date();
  const y = now.getFullYear();
  const m = String(now.getMonth() + 1).padStart(2, '0');
  const d = String(now.getDate()).padStart(2, '0');
  const rand = crypto.randomBytes(4).toString('hex');
  return `req_${y}${m}${d}_${rand}`;
}

export function sendOk<T>(
  reply: FastifyReply,
  data: T,
  message = 'ok',
  httpStatus = 200,
): FastifyReply {
  const reqId = (reply.request as FastifyRequest & { reqId?: string }).reqId || generateRequestId();
  const body: ApiEnvelope<T> = {
    code: ErrorCode.OK,
    message,
    data,
    request_id: reqId,
  };
  return reply.code(httpStatus).send(body);
}

export function sendError(
  reply: FastifyReply,
  code: ErrorCode,
  message: string,
  httpStatus?: number,
  data: unknown = null,
): FastifyReply {
  const reqId = (reply.request as FastifyRequest & { reqId?: string }).reqId || generateRequestId();
  const body: ApiEnvelope<unknown> = {
    code,
    message,
    data,
    request_id: reqId,
  };
  return reply.code(httpStatus ?? defaultHttpStatusForCode(code)).send(body);
}

export function parseWithSchema<S extends ZodTypeAny>(schema: S, input: unknown): z.output<S> {
  const result = schema.safeParse(input);
  if (!result.success) {
    const issues = result.error.issues.map((i) => ({
      path: i.path.join('.'),
      message: i.message,
    }));
    const firstMsg = issues[0]
      ? `${issues[0].path ? `${issues[0].path}: ` : ''}${issues[0].message}`
      : '参数校验失败';
    throw new AppError(ErrorCode.VALIDATION_ERROR, firstMsg, 400, { issues });
  }
  return result.data;
}

export function registerErrorHandling(app: FastifyInstance): void {
  app.addHook('onRequest', async (request, reply) => {
    const incomingId = request.headers['x-request-id'];
    const reqId =
      typeof incomingId === 'string' && incomingId.trim().length > 0
        ? incomingId.trim().slice(0, 64)
        : generateRequestId();
    (request as FastifyRequest & { reqId: string }).reqId = reqId;
    reply.header('X-Request-Id', reqId);
  });

  app.setNotFoundHandler(async (_request, reply) => {
    return sendError(reply, ErrorCode.NOT_FOUND, '接口不存在', 404);
  });

  app.setErrorHandler(async (error: unknown, _request, reply) => {
    if (error instanceof AppError) {
      return sendError(reply, error.code, error.message, error.httpStatus, error.details ?? null);
    }

    if (error instanceof ZodError) {
      return sendError(reply, ErrorCode.VALIDATION_ERROR, '参数校验失败', 400, {
        issues: error.issues,
      });
    }

    const fastifyErr = error as { statusCode?: number; code?: string; message?: string };
    if (
      fastifyErr?.statusCode === 400 ||
      fastifyErr?.code === 'FST_ERR_CTP_INVALID_JSON_BODY' ||
      fastifyErr?.code === 'FST_ERR_CTP_EMPTY_JSON_BODY' ||
      fastifyErr?.code === 'FST_REQ_FILE_TOO_LARGE' ||
      fastifyErr?.code === 'FST_INVALID_MULTIPART_CONTENT_TYPE'
    ) {
      return sendError(
        reply,
        ErrorCode.VALIDATION_ERROR,
        fastifyErr.message || '请求格式错误',
        400,
      );
    }

    app.log.error(error, 'Unhandled server error');
    return sendError(reply, ErrorCode.INTERNAL_ERROR, '服务器内部错误', 500);
  });
}
