import type { FastifyInstance } from 'fastify';
import type { AppConfig } from '../config';
import type { DbAdapter } from '../db';
import { createAuthGuard } from '../middleware/auth';
import { parseWithSchema, sendOk } from '../middleware/errors';
import { newsQuerySchema } from '../schemas';

interface NewsItemRow {
  id: string;
  title: string;
  category: string;
  summary: string;
  content: string;
  published_at: number;
}

export function registerNewsRoutes(
  app: FastifyInstance,
  db: DbAdapter,
  config: AppConfig,
): void {
  const elderAuth = createAuthGuard(db, config, ['ELDER']);

  app.get(
    '/api/v1/news',
    { preHandler: elderAuth },
    async (request, reply) => {
      const query = parseWithSchema(newsQuerySchema, request.query ?? {});

      const items = query.category
        ? db
            .prepare(
              `SELECT id, title, category, summary, content, published_at
               FROM news_items
               WHERE category = ?
               ORDER BY published_at DESC
               LIMIT ?`,
            )
            .all<NewsItemRow>(query.category, query.limit)
        : db
            .prepare(
              `SELECT id, title, category, summary, content, published_at
               FROM news_items
               ORDER BY published_at DESC
               LIMIT ?`,
            )
            .all<NewsItemRow>(query.limit);

      return sendOk(reply, { items });
    },
  );
}
