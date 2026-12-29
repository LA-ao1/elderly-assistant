import fs from 'node:fs';
import path from 'node:path';

export type SqlParam = string | number | bigint | Uint8Array | null | undefined;

export interface RunResult {
  changes: number;
  lastInsertRowid: number;
}

export interface PreparedStmt {
  get<T = Record<string, unknown>>(...params: SqlParam[]): T | undefined;
  all<T = Record<string, unknown>>(...params: SqlParam[]): T[];
  run(...params: SqlParam[]): RunResult;
}

export interface DbAdapter {
  readonly driverName: 'better-sqlite3' | 'node:sqlite';
  readonly dbPath: string;
  exec(sql: string): void;
  prepare(sql: string): PreparedStmt;
  transaction<T>(fn: () => T): T;
  close(): void;
}

function normalizeParams(params: SqlParam[]): Array<string | number | bigint | Uint8Array | null> {
  return params.map((p) => (p === undefined ? null : p));
}

function cloneRow<T>(row: unknown): T | undefined {
  if (row === undefined || row === null) return undefined;
  if (typeof row === 'object') {
    return Object.assign({}, row) as T;
  }
  return row as T;
}

interface RawStatement {
  get(...params: unknown[]): unknown;
  all(...params: unknown[]): unknown[];
  run(...params: unknown[]): { changes: number | bigint; lastInsertRowid: number | bigint };
}

interface RawDatabase {
  exec(sql: string): void;
  prepare(sql: string): RawStatement;
  close(): void;
}

function wrapRawDatabase(
  rawDb: RawDatabase,
  driverName: 'better-sqlite3' | 'node:sqlite',
  dbPath: string,
): DbAdapter {
  let txDepth = 0;

  return {
    driverName,
    dbPath,
    exec(sql: string): void {
      rawDb.exec(sql);
    },
    prepare(sql: string): PreparedStmt {
      const stmt = rawDb.prepare(sql);
      return {
        get<T = Record<string, unknown>>(...params: SqlParam[]): T | undefined {
          return cloneRow<T>(stmt.get(...normalizeParams(params)));
        },
        all<T = Record<string, unknown>>(...params: SqlParam[]): T[] {
          const rows = stmt.all(...normalizeParams(params));
          return rows.map((r) => cloneRow<T>(r) as T);
        },
        run(...params: SqlParam[]): RunResult {
          const result = stmt.run(...normalizeParams(params));
          return {
            changes: Number(result.changes),
            lastInsertRowid: Number(result.lastInsertRowid),
          };
        },
      };
    },
    transaction<T>(fn: () => T): T {
      if (txDepth === 0) {
        rawDb.exec('BEGIN IMMEDIATE');
        txDepth += 1;
        try {
          const result = fn();
          rawDb.exec('COMMIT');
          txDepth -= 1;
          return result;
        } catch (err) {
          txDepth -= 1;
          try {
            rawDb.exec('ROLLBACK');
          } catch {
            // ignore rollback error if already aborted
          }
          throw err;
        }
      } else {
        const sp = `sp_${txDepth}`;
        rawDb.exec(`SAVEPOINT ${sp}`);
        txDepth += 1;
        try {
          const result = fn();
          rawDb.exec(`RELEASE SAVEPOINT ${sp}`);
          txDepth -= 1;
          return result;
        } catch (err) {
          txDepth -= 1;
          try {
            rawDb.exec(`ROLLBACK TO SAVEPOINT ${sp}`);
            rawDb.exec(`RELEASE SAVEPOINT ${sp}`);
          } catch {
            // ignore savepoint rollback errors
          }
          throw err;
        }
      }
    },
    close(): void {
      rawDb.close();
    },
  };
}

export function openSqliteDatabase(dbPath: string): DbAdapter {
  if (dbPath !== ':memory:') {
    const dir = path.dirname(dbPath);
    fs.mkdirSync(dir, { recursive: true });
  }

  // Prefer better-sqlite3 per spec when native module is installed and compatible;
  // fall back cleanly to Node's built-in node:sqlite (DatabaseSync).
  try {
    // eslint-disable-next-line @typescript-eslint/no-require-imports
    const BetterSqlite3 = require('better-sqlite3') as new (file: string) => RawDatabase;
    const raw = new BetterSqlite3(dbPath);
    return wrapRawDatabase(raw, 'better-sqlite3', dbPath);
  } catch {
    // eslint-disable-next-line @typescript-eslint/no-require-imports
    const nodeSqlite = require('node:sqlite') as {
      DatabaseSync: new (file: string) => RawDatabase;
    };
    const raw = new nodeSqlite.DatabaseSync(dbPath);
    return wrapRawDatabase(raw, 'node:sqlite', dbPath);
  }
}
