import cors from '@fastify/cors';
import multipart from '@fastify/multipart';
import Fastify, { type FastifyInstance } from 'fastify';
import { type AppConfig, loadConfig } from './config';
import { type DbAdapter, initDatabase } from './db';
import { registerErrorHandling } from './middleware/errors';
import { registerAuthRoutes } from './routes/auth';
import { registerBillRoutes } from './routes/bills';
import { registerFamilyRoutes } from './routes/family';
import { registerFraudRoutes } from './routes/fraud';
import { registerGuideRoutes } from './routes/guide';
import { registerHealthRoutes } from './routes/health';
import { registerNewsRoutes } from './routes/news';
import { AiService, type FetchLike } from './services/ai';
import { SseManager } from './services/sse';

export interface BuildAppOptions {
  config?: Partial<AppConfig>;
  logger?: boolean;
  fetchFn?: FetchLike;
}

export interface ServerContext {
  app: FastifyInstance;
  db: DbAdapter;
  config: AppConfig;
  sseManager: SseManager;
  aiService: AiService;
}

export async function buildApp(options: BuildAppOptions = {}): Promise<ServerContext> {
  const config = loadConfig(options.config);
  const db = initDatabase(config.dbPath);
  const sseManager = new SseManager(config.sseHeartbeatMs);
  const aiService = new AiService(config, options.fetchFn);

  const app = Fastify({
    logger: options.logger ?? false,
    bodyLimit: 12 * 1024 * 1024, // Support SoM base64 images cleanly
  });

  await app.register(cors, {
    origin: true,
    methods: ['GET', 'POST', 'PATCH', 'DELETE', 'OPTIONS'],
  });

  await app.register(multipart, {
    limits: {
      fileSize: 10 * 1024 * 1024, // 10MB audio file cap
      files: 2,
    },
  });

  registerErrorHandling(app);
  registerHealthRoutes(app, db, aiService);
  registerAuthRoutes(app, db, config);
  registerFamilyRoutes(app, db, config, sseManager);
  registerFraudRoutes(app, db, config, sseManager, aiService);
  registerBillRoutes(app, db, config, sseManager);
  registerGuideRoutes(app, db, config, aiService);
  registerNewsRoutes(app, db, config);

  app.addHook('onClose', async () => {
    sseManager.closeAll();
    db.close();
  });

  return { app, db, config, sseManager, aiService };
}
