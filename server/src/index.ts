import { buildApp } from './app';

async function main() {
  const { app, config, db } = await buildApp({ logger: true });

  const shutdown = async (signal: string) => {
    app.log.info(`Received ${signal}, shutting down gracefully...`);
    try {
      await app.close();
    } finally {
      process.exit(0);
    }
  };

  process.on('SIGINT', () => void shutdown('SIGINT'));
  process.on('SIGTERM', () => void shutdown('SIGTERM'));

  try {
    await app.listen({ port: config.port, host: config.host });
    app.log.info(
      `Elderly Assistant server listening on http://${config.host}:${config.port} (SQLite driver: ${db.driverName}, db: ${db.dbPath})`,
    );
  } catch (err) {
    app.log.error(err);
    await app.close();
    process.exit(1);
  }
}

void main();
