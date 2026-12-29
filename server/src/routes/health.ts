import type { FastifyInstance } from 'fastify';
import type { DbAdapter } from '../db';
import { sendOk } from '../middleware/errors';
import type { AiService } from '../services/ai';

export function registerHealthRoutes(
  app: FastifyInstance,
  db: DbAdapter,
  aiService: AiService,
): void {
  const handler = async (_request: unknown, reply: Parameters<typeof sendOk>[0]) => {
    const ping = db.prepare('SELECT 1 AS ok').get<{ ok: number }>();
    return sendOk(reply, {
      status: 'ok',
      server_time: Date.now(),
      db: ping?.ok === 1 ? 'ok' : 'error',
      db_driver: db.driverName,
      ai_mode: {
        llm: aiService.isLlmLive ? 'live' : 'mock',
        vlm: aiService.isVlmLive ? 'live' : 'mock',
        asr: aiService.isAsrLive ? 'live' : 'mock',
      },
    });
  };

  app.get('/health', handler);
  app.get('/api/v1/health', handler);
}
