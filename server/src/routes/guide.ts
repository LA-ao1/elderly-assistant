import type { FastifyInstance } from 'fastify';
import type { AppConfig } from '../config';
import type { DbAdapter } from '../db';
import { createAuthGuard } from '../middleware/auth';
import { AppError, ErrorCode, parseWithSchema, sendOk } from '../middleware/errors';
import { guideFallbackSchema, guideIntentSchema } from '../schemas';
import type { AiService } from '../services/ai';

export function registerGuideRoutes(
  app: FastifyInstance,
  db: DbAdapter,
  config: AppConfig,
  aiService: AiService,
): void {
  const elderAuth = createAuthGuard(db, config, ['ELDER']);

  app.post(
    '/api/v1/asr/recognize',
    { preHandler: elderAuth },
    async (request, reply) => {
      if (!request.isMultipart()) {
        throw new AppError(
          ErrorCode.VALIDATION_ERROR,
          '请使用 multipart/form-data 上传 audio 音频文件',
          400,
        );
      }

      let audioBuffer: Buffer | null = null;
      let filename = 'audio.wav';
      let mimeType = 'audio/wav';

      const parts = request.parts();
      for await (const part of parts) {
        if (part.type === 'file' && (part.fieldname === 'audio' || !audioBuffer)) {
          const buf = await part.toBuffer();
          if (part.fieldname === 'audio' || !audioBuffer) {
            audioBuffer = buf;
            filename = part.filename || 'audio.wav';
            mimeType = part.mimetype || 'audio/wav';
          }
        }
      }

      if (!audioBuffer || audioBuffer.length === 0) {
        throw new AppError(ErrorCode.VALIDATION_ERROR, '缺少有效的 audio 音频文件内容', 400);
      }

      const result = await aiService.recognizeAsr({
        buffer: audioBuffer,
        filename,
        mimeType,
      });

      return sendOk(reply, result);
    },
  );

  app.post(
    '/api/v1/guide/intent',
    { preHandler: elderAuth },
    async (request, reply) => {
      const body = parseWithSchema(guideIntentSchema, request.body);
      const result = await aiService.classifyIntent({
        utterance: body.utterance,
        available_scripts: body.available_scripts,
      });
      return sendOk(reply, result);
    },
  );

  app.post(
    '/api/v1/guide/fallback',
    { preHandler: elderAuth },
    async (request, reply) => {
      const body = parseWithSchema(guideFallbackSchema, request.body);
      const result = await aiService.guideFallback({
        task_goal: body.task_goal,
        step_index: body.step_index,
        step_history: body.step_history,
        image_base64: body.image_base64,
        elements: body.elements,
      });
      return sendOk(reply, result);
    },
  );
}
