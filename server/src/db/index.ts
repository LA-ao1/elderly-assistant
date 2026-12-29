import { DbAdapter, openSqliteDatabase } from './adapter';
import { applySchema } from './schema';
import { seedDatabase } from './seed';

export function initDatabase(dbPath: string): DbAdapter {
  const db = openSqliteDatabase(dbPath);
  applySchema(db);
  seedDatabase(db);
  return db;
}

export type { DbAdapter, PreparedStmt, RunResult, SqlParam } from './adapter';
export { computeSha256, INITIAL_FRAUD_RULES_V1 } from './seed';
export type { FraudKeywordRule, FraudRulesPayload } from './seed';
