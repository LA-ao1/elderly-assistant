import path from 'node:path';
import dotenv from 'dotenv';

dotenv.config({ path: path.resolve(__dirname, '../../.env') });

export interface AppConfig {
  port: number;
  host: string;
  dbPath: string;
  jwtSecret: string;
  jwtExpiresIn: string;
  llmBaseUrl: string;
  llmApiKey: string;
  llmModel: string;
  vlmBaseUrl: string;
  vlmApiKey: string;
  vlmModel: string;
  asrBaseUrl: string;
  asrApiKey: string;
  asrModel: string;
  fraudReviewTimeoutMs: number;
  guideFallbackTimeoutMs: number;
  asrTimeoutMs: number;
  sseHeartbeatMs: number;
}

function parsePositiveInt(val: string | undefined, fallback: number): number {
  if (!val) return fallback;
  const parsed = Number.parseInt(val, 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback;
}

export function loadConfig(overrides: Partial<AppConfig> = {}): AppConfig {
  const defaultDbPath = path.resolve(__dirname, '../../data/elderly.db');
  const rawDbPath = process.env.DB_PATH?.trim();
  const resolvedDbPath =
    !rawDbPath
      ? defaultDbPath
      : rawDbPath === ':memory:'
        ? ':memory:'
        : path.isAbsolute(rawDbPath)
          ? rawDbPath
          : path.resolve(__dirname, '../..', rawDbPath);

  const llmBaseUrl = (process.env.LLM_BASE_URL || 'https://api.openai.com/v1').replace(/\/+$/, '');
  const llmApiKey = (process.env.LLM_API_KEY || '').trim();
  const llmModel = (process.env.LLM_MODEL || 'gpt-4o-mini').trim();

  const vlmBaseUrl = (process.env.VLM_BASE_URL || llmBaseUrl).replace(/\/+$/, '');
  const vlmApiKey = (process.env.VLM_API_KEY || llmApiKey).trim();
  const vlmModel = (process.env.VLM_MODEL || llmModel).trim();

  const asrBaseUrl = (process.env.ASR_BASE_URL || llmBaseUrl).replace(/\/+$/, '');
  const asrApiKey = (process.env.ASR_API_KEY || '').trim();
  const asrModel = (process.env.ASR_MODEL || 'whisper-1').trim();

  return {
    port: parsePositiveInt(process.env.PORT, 3000),
    host: process.env.HOST?.trim() || '0.0.0.0',
    dbPath: resolvedDbPath,
    jwtSecret: process.env.JWT_SECRET?.trim() || 'elderly-assistant-dev-jwt-secret-change-me',
    jwtExpiresIn: process.env.JWT_EXPIRES_IN?.trim() || '30d',
    llmBaseUrl,
    llmApiKey,
    llmModel,
    vlmBaseUrl,
    vlmApiKey,
    vlmModel,
    asrBaseUrl,
    asrApiKey,
    asrModel,
    fraudReviewTimeoutMs: parsePositiveInt(process.env.FRAUD_REVIEW_TIMEOUT_MS, 6000),
    guideFallbackTimeoutMs: parsePositiveInt(process.env.GUIDE_FALLBACK_TIMEOUT_MS, 8000),
    asrTimeoutMs: parsePositiveInt(process.env.ASR_TIMEOUT_MS, 5000),
    sseHeartbeatMs: parsePositiveInt(process.env.SSE_HEARTBEAT_MS, 25000),
    ...overrides,
  };
}
