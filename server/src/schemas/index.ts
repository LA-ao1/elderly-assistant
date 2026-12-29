import { z } from 'zod';

export const registerSchema = z.object({
  phone: z
    .string()
    .trim()
    .min(6, '手机号格式不正确')
    .max(20, '手机号长度不能超过20位')
    .regex(/^[+\d][\d\s-]{5,19}$/, '手机号仅支持数字与区号'),
  password: z.string().min(6, '密码至少需要6位').max(128, '密码过长'),
  nickname: z.string().trim().min(1, '昵称不能为空').max(50, '昵称过长'),
  family_name: z.string().trim().min(1, '家庭名称不能为空').max(60, '家庭名称过长'),
});

export const loginSchema = z.object({
  phone: z.string().trim().min(1, '手机号不能为空'),
  password: z.string().min(1, '密码不能为空'),
});

export const bindCodeSchema = z
  .object({
    elder_nickname: z.string().trim().min(1).max(30).optional().default('长辈'),
  })
  .default({ elder_nickname: '长辈' });

export const elderBindSchema = z.object({
  code: z.string().trim().min(4, '绑定码格式不正确').max(16, '绑定码格式不正确'),
  device_uuid: z.string().trim().min(4, 'device_uuid 不能为空').max(128),
  device_model: z.string().trim().max(100).optional().default('Android Device'),
});

export const elderHeartbeatSchema = z
  .object({
    ads_blocked_delta: z.number().int().min(0).max(100000).optional().default(0),
  })
  .default({ ads_blocked_delta: 0 });

export const guardPinSchema = z.object({
  guard_pin: z.string().regex(/^\d{4}$/, '维护 PIN 码必须为4位数字'),
});

export const fraudKeywordRuleSchema = z.object({
  id: z.string().trim().min(1).max(64),
  pattern: z.string().min(1).max(500),
  score: z.number().int().min(1).max(100),
  category: z.string().trim().min(1).max(64),
});

export const publishRulesContentSchema = z.object({
  blocked_phone_prefixes: z.array(z.string().trim().min(1)).default([]),
  blocked_phones: z.array(z.string().trim().min(1)).default([]),
  keyword_rules: z.array(fraudKeywordRuleSchema).default([]),
  url_patterns: z.array(z.string().min(1)).default([]),
});

export const publishRulesBodySchema = z.union([
  z.object({ rules: publishRulesContentSchema }).transform((v) => v.rules),
  publishRulesContentSchema,
]);

export const rulesLatestQuerySchema = z.object({
  version: z.coerce.number().int().min(0).optional().default(0),
});

export const channelEnum = z.enum(['SMS', 'CALL', 'SCREEN']);
export const riskLevelEnum = z.enum(['LOW', 'MEDIUM', 'HIGH']);
export const alertStatusEnum = z.enum(['UNREAD', 'ACKNOWLEDGED']);

export const fraudReviewSchema = z.object({
  channel: channelEnum,
  source_app: z.string().trim().max(120).optional().default('未知应用'),
  masked_content: z.string().trim().min(1, '复核文本不能为空').max(4000),
  local_score: z.number().min(0).max(200),
  matched_rule_ids: z.array(z.string().trim().min(1)).optional().default([]),
});

export const createAlertSchema = z.object({
  channel: channelEnum,
  source_app: z.string().trim().max(120).optional().default('未知应用'),
  risk_level: riskLevelEnum,
  category: z.string().trim().max(64).optional().default('疑似诈骗'),
  summary: z.string().trim().min(1, '预警摘要不能为空').max(1000),
  ai_reason: z.string().trim().max(1000).optional(),
  created_at: z.number().int().positive().optional(),
});

export const listAlertsQuerySchema = z.object({
  status: alertStatusEnum.optional(),
  limit: z.coerce.number().int().min(1).max(200).optional().default(50),
});

export const billTypeEnum = z.enum(['ELECTRICITY', 'WATER', 'GAS']);
export const billStatusEnum = z.enum(['PENDING', 'PAID', 'CANCELLED']);

export const createBillSchema = z.object({
  bill_type: billTypeEnum,
  account_no: z
    .string()
    .trim()
    .min(3, '户号长度至少为3位')
    .max(64, '户号长度不能超过64位')
    .regex(/^[A-Za-z0-9_-]+$/, '户号仅支持数字、字母、短横线或下划线'),
  amount_cents: z
    .number()
    .int('金额必须为整数分')
    .min(1, '金额必须大于0')
    .max(999999, '单笔缴费金额不能超过 9999.99 元'),
  elder_note: z.string().trim().max(300).optional(),
});

export const listBillsQuerySchema = z.object({
  status: billStatusEnum.optional(),
  limit: z.coerce.number().int().min(1).max(200).optional().default(50),
});

export const updateBillStatusSchema = z.object({
  status: z.enum(['PAID', 'CANCELLED']),
  family_note: z.string().trim().max(300).optional(),
});

export const availableScriptSchema = z.union([
  z.string().trim().min(1),
  z.object({
    script_id: z.string().trim().min(1),
    title: z.string().optional(),
    keywords: z.array(z.string()).optional(),
  }),
]);

export const guideIntentSchema = z.object({
  utterance: z.string().trim().min(1, '语音转写文本不能为空').max(500),
  available_scripts: z.array(availableScriptSchema).optional().default([]),
});

export const somElementSchema = z.object({
  id: z.number().int().positive(),
  text: z.string().optional().default(''),
  desc: z.string().optional().default(''),
  bounds: z.union([z.array(z.number()), z.string()]).optional(),
});

export const guideFallbackSchema = z.object({
  task_goal: z.string().trim().min(1, '任务目标不能为空').max(300),
  step_index: z.number().int().min(0).max(50).default(0),
  step_history: z.array(z.string().max(300)).optional().default([]),
  image_base64: z.string().min(1, '缺少 SoM 标号截图'),
  elements: z.array(somElementSchema).max(100),
});

export const syncQuerySchema = z.object({
  since: z.coerce.number().int().min(0).optional().default(0),
});

export const newsQuerySchema = z.object({
  category: z.enum(['民生', '防骗', '养生']).optional(),
  limit: z.coerce.number().int().min(1).max(100).optional().default(20),
});
