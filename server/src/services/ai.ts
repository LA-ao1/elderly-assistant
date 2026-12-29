import type { AppConfig } from '../config';
import { AppError, ErrorCode } from '../middleware/errors';

export type FetchLike = typeof fetch;

export interface FraudReviewInput {
  channel: 'SMS' | 'CALL' | 'SCREEN';
  source_app: string;
  masked_content: string;
  local_score: number;
  matched_rule_ids: string[];
}

export interface FraudReviewResult {
  is_fraud: boolean;
  risk_level: 'LOW' | 'MEDIUM' | 'HIGH';
  category: string;
  reason_for_elder: string;
  summary_for_family: string;
}

export interface AvailableScriptItem {
  script_id: string;
  title?: string;
  keywords?: string[];
}

export interface GuideIntentInput {
  utterance: string;
  available_scripts: Array<string | AvailableScriptItem>;
}

export interface GuideIntentResult {
  mode: 'SCRIPT' | 'FALLBACK';
  script_id: string | null;
  task_goal: string;
}

export interface SomElement {
  id: number;
  text?: string;
  desc?: string;
  bounds?: number[] | string;
}

export interface GuideFallbackInput {
  task_goal: string;
  step_index: number;
  step_history: string[];
  image_base64: string;
  elements: SomElement[];
}

export interface GuideFallbackResult {
  action: 'CLICK' | 'SCROLL_DOWN' | 'INPUT' | 'DONE' | 'CANNOT_HELP';
  mark_id: number | null;
  narration: string;
  confidence: number;
}

export interface AsrRecognizeInput {
  buffer: Buffer;
  filename: string;
  mimeType: string;
}

export interface AsrRecognizeResult {
  text: string;
  duration_ms: number;
}

const BUILTIN_SCRIPT_MATCHERS: Array<{
  script_id: string;
  title: string;
  keywords: string[];
}> = [
  {
    script_id: 'wx_red_packet',
    title: '微信发红包',
    keywords: ['红包', '发红包', '转钱', '给孙子', '压岁钱', '发个包'],
  },
  {
    script_id: 'wx_scan',
    title: '微信扫一扫',
    keywords: ['扫码', '扫一扫', '二维码', '扫二维码', '扫一下'],
  },
  {
    script_id: 'wx_video_call',
    title: '微信视频通话',
    keywords: ['视频', '打视频', '视频通话', '看孙子', '视频聊天', '打个视频'],
  },
  {
    script_id: 'hospital_register',
    title: '手机挂号',
    keywords: ['挂号', '看病', '约医生', '预约挂号', '去医院', '门诊'],
  },
];

function extractJsonObject(raw: string): Record<string, unknown> {
  const trimmed = raw.trim();
  const fenced = trimmed.match(/```(?:json)?\s*([\s\S]*?)```/i);
  const candidate = fenced ? fenced[1].trim() : trimmed;
  const start = candidate.indexOf('{');
  const end = candidate.lastIndexOf('}');
  if (start === -1 || end === -1 || end <= start) {
    throw new Error('Upstream AI response did not contain a JSON object');
  }
  return JSON.parse(candidate.slice(start, end + 1)) as Record<string, unknown>;
}

function estimateAudioDurationMs(buffer: Buffer, filename: string): number {
  if (buffer.length >= 44 && buffer.subarray(0, 4).toString('ascii') === 'RIFF') {
    const byteRate = buffer.readUInt32LE(28);
    if (byteRate > 0) {
      const dataSize = Math.max(0, buffer.length - 44);
      return Math.max(300, Math.round((dataSize / byteRate) * 1000));
    }
  }
  if (filename.toLowerCase().endsWith('.amr')) {
    return Math.max(500, Math.round((buffer.length / 1600) * 1000));
  }
  // Default 16kHz 16-bit mono PCM estimate (32 bytes / ms)
  return Math.max(400, Math.min(10000, Math.round(buffer.length / 32) || 1500));
}

export class AiService {
  private readonly config: AppConfig;
  private readonly fetchFn: FetchLike;

  constructor(config: AppConfig, fetchFn: FetchLike = fetch) {
    this.config = config;
    this.fetchFn = fetchFn;
  }

  public get isLlmLive(): boolean {
    return this.config.llmApiKey.length > 0;
  }

  public get isVlmLive(): boolean {
    return this.config.vlmApiKey.length > 0;
  }

  public get isAsrLive(): boolean {
    return this.config.asrApiKey.length > 0;
  }

  public async reviewFraud(input: FraudReviewInput): Promise<FraudReviewResult> {
    if (!this.isLlmLive) {
      return this.mockReviewFraud(input);
    }

    const systemPrompt = [
      '你是面向中国老年人的反电信诈骗安全复核专家。',
      '请根据脱敏文本、来源通道和本地规则初筛得分判断是否存在诈骗风险。',
      '必须严格输出单个 JSON 对象，不要输出任何额外解释，字段如下：',
      '{"is_fraud": boolean, "risk_level": "LOW"|"MEDIUM"|"HIGH", "category": string, "reason_for_elder": string, "summary_for_family": string}',
      '其中 reason_for_elder 必须通俗易懂、适合大字朗读给长辈听（不超过60字）；summary_for_family 简洁说明渠道、话术特征与风险等级。',
    ].join('\n');

    const userPrompt = JSON.stringify({
      channel: input.channel,
      source_app: input.source_app,
      masked_content: input.masked_content,
      local_score: input.local_score,
      matched_rule_ids: input.matched_rule_ids,
    });

    const parsed = await this.callOpenAiJson(
      this.config.llmBaseUrl,
      this.config.llmApiKey,
      this.config.llmModel,
      [
        { role: 'system', content: systemPrompt },
        { role: 'user', content: userPrompt },
      ],
      this.config.fraudReviewTimeoutMs,
    );

    const riskRaw = String(parsed.risk_level || 'LOW').toUpperCase();
    const riskLevel: 'LOW' | 'MEDIUM' | 'HIGH' =
      riskRaw === 'HIGH' || riskRaw === 'MEDIUM' || riskRaw === 'LOW' ? riskRaw : 'MEDIUM';
    const isFraud =
      typeof parsed.is_fraud === 'boolean' ? parsed.is_fraud : riskLevel !== 'LOW';

    return {
      is_fraud: isFraud,
      risk_level: riskLevel,
      category: String(parsed.category || (isFraud ? '疑似诈骗' : '正常信息')),
      reason_for_elder: String(
        parsed.reason_for_elder ||
          (isFraud
            ? '这条内容很像诈骗，千万不要转账、不要点陌生链接，请先问问儿女。'
            : '这条信息目前看起来比较安全，但涉及钱财仍请多留心。'),
      ),
      summary_for_family: String(
        parsed.summary_for_family ||
          `${input.source_app}（${input.channel}）触发复核，判定风险等级：${riskLevel}`,
      ),
    };
  }

  public async classifyIntent(input: GuideIntentInput): Promise<GuideIntentResult> {
    if (!this.isLlmLive) {
      return this.mockClassifyIntent(input);
    }

    const scriptsDesc =
      input.available_scripts.length > 0
        ? input.available_scripts
        : BUILTIN_SCRIPT_MATCHERS;

    const systemPrompt = [
      '你是老年智能手机教学助手的意图分类器。',
      '根据老人说的口语化句子，判断是否命中已提供的预置教学脚本列表。',
      '如果命中某个脚本，返回 {"mode": "SCRIPT", "script_id": "<命中的script_id>", "task_goal": "<清晰的任务目标>"}。',
      '如果未命中任何脚本，返回 {"mode": "FALLBACK", "script_id": null, "task_goal": "<提炼后的任务目标>"}。',
      '严格输出 JSON 对象。',
    ].join('\n');

    const parsed = await this.callOpenAiJson(
      this.config.llmBaseUrl,
      this.config.llmApiKey,
      this.config.llmModel,
      [
        { role: 'system', content: systemPrompt },
        {
          role: 'user',
          content: JSON.stringify({
            utterance: input.utterance,
            available_scripts: scriptsDesc,
          }),
        },
      ],
      this.config.fraudReviewTimeoutMs,
    );

    const mode = String(parsed.mode || 'FALLBACK').toUpperCase() === 'SCRIPT' ? 'SCRIPT' : 'FALLBACK';
    const scriptId =
      mode === 'SCRIPT' && typeof parsed.script_id === 'string' && parsed.script_id.trim().length > 0
        ? parsed.script_id.trim()
        : null;

    return {
      mode: scriptId ? 'SCRIPT' : 'FALLBACK',
      script_id: scriptId,
      task_goal: String(parsed.task_goal || input.utterance),
    };
  }

  public async guideFallback(input: GuideFallbackInput): Promise<GuideFallbackResult> {
    if (!this.isVlmLive) {
      return this.mockGuideFallback(input);
    }

    const validIds = new Set(input.elements.map((e) => e.id));
    const systemPrompt = [
      '你是老年人手机操作视觉引导专家（SoM Set-of-Mark 模式）。',
      '截图上的可点击控件已标有编号 [1]..[N]，并且下方提供了控件表 elements。',
      '请根据老人任务目标 task_goal 和当前步骤历史，给出下一步指引。',
      '严禁猜测像素坐标！若 action 为 CLICK 或 INPUT，mark_id 必须是 elements 中真实存在的数字 id。',
      '严格输出 JSON：{"action":"CLICK"|"SCROLL_DOWN"|"INPUT"|"DONE"|"CANNOT_HELP","mark_id":number|null,"narration":string,"confidence":number}',
      'narration 要亲切大白话、适合语音播报给老人（不超过35字）。',
    ].join('\n');

    const imageUrl = input.image_base64.startsWith('data:')
      ? input.image_base64
      : `data:image/jpeg;base64,${input.image_base64}`;

    const parsed = await this.callOpenAiJson(
      this.config.vlmBaseUrl,
      this.config.vlmApiKey,
      this.config.vlmModel,
      [
        { role: 'system', content: systemPrompt },
        {
          role: 'user',
          content: [
            {
              type: 'text',
              text: JSON.stringify({
                task_goal: input.task_goal,
                step_index: input.step_index,
                step_history: input.step_history,
                elements: input.elements,
              }),
            },
            {
              type: 'image_url',
              image_url: { url: imageUrl },
            },
          ],
        },
      ],
      this.config.guideFallbackTimeoutMs,
    );

    const rawAction = String(parsed.action || 'CANNOT_HELP').toUpperCase();
    const allowedActions = ['CLICK', 'SCROLL_DOWN', 'INPUT', 'DONE', 'CANNOT_HELP'] as const;
    const action: GuideFallbackResult['action'] = (allowedActions as readonly string[]).includes(
      rawAction,
    )
      ? (rawAction as GuideFallbackResult['action'])
      : 'CANNOT_HELP';

    let markId: number | null =
      typeof parsed.mark_id === 'number' && Number.isInteger(parsed.mark_id)
        ? parsed.mark_id
        : null;

    if ((action === 'CLICK' || action === 'INPUT') && (markId === null || !validIds.has(markId))) {
      return {
        action: 'CANNOT_HELP',
        mark_id: null,
        narration: '当前画面不太清楚，请点下方按钮再试一次或呼叫儿女帮忙。',
        confidence: 0.2,
      };
    }

    const rawConfidence = typeof parsed.confidence === 'number' ? parsed.confidence : 0.75;
    const confidence = Math.max(0, Math.min(1, rawConfidence));

    return {
      action,
      mark_id: action === 'CLICK' || action === 'INPUT' ? markId : null,
      narration: String(parsed.narration || '请按照屏幕上的亮橙色框点击即可。'),
      confidence,
    };
  }

  public async recognizeAsr(input: AsrRecognizeInput): Promise<AsrRecognizeResult> {
    const durationMs = estimateAudioDurationMs(input.buffer, input.filename);

    if (!this.isAsrLive) {
      return this.mockRecognizeAsr(input, durationMs);
    }

    const form = new FormData();
    const blob = new Blob([new Uint8Array(input.buffer)], {
      type: input.mimeType || 'audio/wav',
    });
    form.append('file', blob, input.filename || 'audio.wav');
    form.append('model', this.config.asrModel);
    form.append('language', 'zh');

    let response: Response;
    try {
      response = await this.fetchFn(`${this.config.asrBaseUrl}/audio/transcriptions`, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${this.config.asrApiKey}`,
        },
        body: form,
        signal: AbortSignal.timeout(this.config.asrTimeoutMs),
      });
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'ASR upstream error';
      throw new AppError(ErrorCode.UPSTREAM_AI_ERROR, `云端语音识别服务超时或不可用: ${msg}`, 502);
    }

    if (!response.ok) {
      throw new AppError(
        ErrorCode.UPSTREAM_AI_ERROR,
        `云端语音识别服务返回异常状态 ${response.status}`,
        502,
      );
    }

    try {
      const body = (await response.json()) as { text?: string; duration?: number };
      const text = typeof body.text === 'string' ? body.text.trim() : '';
      const serverDuration =
        typeof body.duration === 'number' && body.duration > 0
          ? Math.round(body.duration * 1000)
          : durationMs;
      return { text, duration_ms: serverDuration };
    } catch {
      throw new AppError(ErrorCode.UPSTREAM_AI_ERROR, '云端语音识别响应解析失败', 502);
    }
  }

  private async callOpenAiJson(
    baseUrl: string,
    apiKey: string,
    model: string,
    messages: Array<{ role: 'system' | 'user'; content: unknown }>,
    timeoutMs: number,
  ): Promise<Record<string, unknown>> {
    let response: Response;
    try {
      response = await this.fetchFn(`${baseUrl}/chat/completions`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${apiKey}`,
        },
        body: JSON.stringify({
          model,
          temperature: 0.1,
          response_format: { type: 'json_object' },
          messages,
        }),
        signal: AbortSignal.timeout(timeoutMs),
      });
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'AI upstream request failed';
      throw new AppError(ErrorCode.UPSTREAM_AI_ERROR, `上游 AI 服务超时或异常: ${msg}`, 502);
    }

    if (!response.ok) {
      throw new AppError(
        ErrorCode.UPSTREAM_AI_ERROR,
        `上游 AI 服务返回异常状态 ${response.status}`,
        502,
      );
    }

    try {
      const body = (await response.json()) as {
        choices?: Array<{ message?: { content?: string } }>;
      };
      const content = body.choices?.[0]?.message?.content;
      if (typeof content !== 'string' || !content.trim()) {
        throw new Error('Empty AI message content');
      }
      return extractJsonObject(content);
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Invalid JSON from AI';
      throw new AppError(ErrorCode.UPSTREAM_AI_ERROR, `上游 AI 响应解析失败: ${msg}`, 502);
    }
  }

  private mockReviewFraud(input: FraudReviewInput): FraudReviewResult {
    const text = input.masked_content;
    const patterns: Array<{
      regex: RegExp;
      category: string;
      severity: 'HIGH' | 'MEDIUM';
      elderReason: string;
    }> = [
      {
        regex: /公检法|通缉令|安全账户|涉嫌洗钱|资金清查|逮捕令/,
        category: '冒充公检法',
        severity: 'HIGH',
        elderReason: '公检法绝不会让您把钱转到安全账户，这是典型的诈骗，请立刻挂断并联系儿女！',
      },
      {
        regex: /屏幕共享|下载会议软件|远程协助|云视讯|银联会议/,
        category: '诱导屏幕共享',
        severity: 'HIGH',
        elderReason: '千万不要开启屏幕共享或下载陌生会议软件，对方会看到您的密码和验证码！',
      },
      {
        regex: /百万保障|自动扣费|关闭免密|取消续费|客服退款/,
        category: '冒充客服关闭扣费',
        severity: 'HIGH',
        elderReason: '微信百万保障是官方免费功能，不会自动扣费，对方是在冒充客服骗钱！',
      },
      {
        regex: /验证码|银行卡密码|转账到指定账户|先交手续费|保证金|解冻费/,
        category: '索要验证码或转账诈骗',
        severity: 'HIGH',
        elderReason: '凡是索要短信验证码、银行密码或让您先转保证金的都是骗子，切勿操作！',
      },
      {
        regex: /中奖|刷单|高额回报|稳赚不赔|养老投资|原始股|领红包/,
        category: '中奖/投资理财诈骗',
        severity: 'MEDIUM',
        elderReason: '这条消息承诺中奖或高额返利，很可能是诈骗圈套，请先和儿女商量再决定。',
      },
      {
        regex: /https?:\/\/[^\s]*\.(xyz|top|cc|vip|icu)/i,
        category: '可疑钓鱼链接',
        severity: 'MEDIUM',
        elderReason: '内容中包含来源不明的陌生链接，请不要点击，避免手机中毒或泄露银行卡信息。',
      },
    ];

    const matched = patterns.find((p) => p.regex.test(text));
    if (matched) {
      const riskLevel: 'HIGH' | 'MEDIUM' =
        matched.severity === 'HIGH' || input.local_score >= 65 ? 'HIGH' : 'MEDIUM';
      return {
        is_fraud: true,
        risk_level: riskLevel,
        category: matched.category,
        reason_for_elder: matched.elderReason,
        summary_for_family: `${input.source_app}（${input.channel}）检测到${matched.category}高危话术（本地初筛分 ${input.local_score}），内容摘要：${text.slice(0, 80)}`,
      };
    }

    if (input.local_score >= 80) {
      return {
        is_fraud: true,
        risk_level: 'HIGH',
        category: '高危疑似诈骗',
        reason_for_elder: '系统检测到多条高危风险特征，请不要点击链接或转账，建议立即联系儿女核实。',
        summary_for_family: `${input.source_app}（${input.channel}）本地规则高分预警（${input.local_score}分）：${text.slice(0, 80)}`,
      };
    }

    if (input.local_score >= 50) {
      return {
        is_fraud: true,
        risk_level: 'MEDIUM',
        category: '可疑诱导信息',
        reason_for_elder: '这条信息存在一定安全风险，涉及钱财或个人证件时请务必先问问儿女。',
        summary_for_family: `${input.source_app}（${input.channel}）存在中度可疑特征（${input.local_score}分）：${text.slice(0, 80)}`,
      };
    }

    return {
      is_fraud: false,
      risk_level: 'LOW',
      category: '正常信息',
      reason_for_elder: '这条信息暂未发现明显诈骗特征，但如涉及转账汇款仍请多加谨慎。',
      summary_for_family: `${input.source_app}（${input.channel}）复核结果为低风险。`,
    };
  }

  private mockClassifyIntent(input: GuideIntentInput): GuideIntentResult {
    const utterance = input.utterance.trim();

    // Build candidate list from caller-provided available_scripts merged with builtin keywords
    const allowedIds = new Set<string>();
    const candidates: Array<{ script_id: string; title: string; keywords: string[] }> = [];

    if (input.available_scripts.length > 0) {
      for (const item of input.available_scripts) {
        if (typeof item === 'string') {
          allowedIds.add(item);
          const builtin = BUILTIN_SCRIPT_MATCHERS.find((b) => b.script_id === item);
          candidates.push({
            script_id: item,
            title: builtin?.title ?? item,
            keywords: builtin?.keywords ?? [item],
          });
        } else {
          allowedIds.add(item.script_id);
          const builtin = BUILTIN_SCRIPT_MATCHERS.find((b) => b.script_id === item.script_id);
          candidates.push({
            script_id: item.script_id,
            title: item.title ?? builtin?.title ?? item.script_id,
            keywords: [
              ...(item.keywords ?? []),
              ...(builtin?.keywords ?? []),
              ...(item.title ? [item.title] : []),
            ],
          });
        }
      }
    } else {
      for (const b of BUILTIN_SCRIPT_MATCHERS) {
        allowedIds.add(b.script_id);
        candidates.push(b);
      }
    }

    for (const candidate of candidates) {
      if (!allowedIds.has(candidate.script_id)) continue;
      const hit = candidate.keywords.some((kw) => kw && utterance.includes(kw));
      if (hit) {
        return {
          mode: 'SCRIPT',
          script_id: candidate.script_id,
          task_goal: candidate.title,
        };
      }
    }

    return {
      mode: 'FALLBACK',
      script_id: null,
      task_goal: utterance,
    };
  }

  private mockGuideFallback(input: GuideFallbackInput): GuideFallbackResult {
    if (input.step_index >= 8) {
      return {
        action: 'DONE',
        mark_id: null,
        narration: '操作步骤已经完成啦，您做得真棒！',
        confidence: 0.9,
      };
    }

    if (input.elements.length === 0) {
      return {
        action: 'CANNOT_HELP',
        mark_id: null,
        narration: '当前屏幕没有识别到可点击按钮，您可以点下面按钮找儿女帮忙。',
        confidence: 0.35,
      };
    }

    const goal = input.task_goal;
    const historyText = input.step_history.join(' ');

    // Step-aware heuristics for common demo goals (e.g., "把微信字体调大一点")
    const goalHints: Array<{ match: RegExp; preferredTokens: string[] }> = [
      {
        match: /字体|字号|调大|放大/,
        preferredTokens: ['字体大小', '字体', '通用', '设置', '关怀模式', '我'],
      },
      {
        match: /挂号|医院|看病|科室/,
        preferredTokens: ['预约挂号', '医疗健康', '挂号', '服务', '我'],
      },
      {
        match: /红包/,
        preferredTokens: ['红包', '塞钱进红包', '更多功能', '+', '微信'],
      },
      {
        match: /扫|二维码/,
        preferredTokens: ['扫一扫', '更多功能', '+'],
      },
      {
        match: /视频/,
        preferredTokens: ['视频通话', '更多功能', '+'],
      },
      {
        match: /亮度|声音|音量|铃声|wifi|网络/i,
        preferredTokens: ['显示', '声音', 'WLAN', '网络', '设置'],
      },
    ];

    const matchedHint = goalHints.find((h) => h.match.test(goal));

    let bestElement: SomElement | null = null;
    let bestScore = -1;

    for (const el of input.elements) {
      const label = `${el.text || ''} ${el.desc || ''}`.trim();
      let score = 0;

      if (matchedHint) {
        for (let idx = 0; idx < matchedHint.preferredTokens.length; idx += 1) {
          const token = matchedHint.preferredTokens[idx];
          if (label.includes(token)) {
            // Higher priority for earlier tokens (more specific steps like "字体大小" over "我")
            score += 100 - idx * 12;
            break;
          }
        }
      }

      // Direct character/token overlap with goal
      if (label.length > 0) {
        for (const ch of label) {
          if (ch.trim() && goal.includes(ch)) {
            score += 5;
          }
        }
      }

      // Avoid repeating an element already clicked in step_history if another option exists
      if (label.length > 0 && historyText.includes(label)) {
        score -= 20;
      }

      if (score > bestScore) {
        bestScore = score;
        bestElement = el;
      }
    }

    if (!bestElement) {
      bestElement = input.elements[0];
    }

    const displayLabel = (bestElement.text || bestElement.desc || `第${bestElement.id}号按钮`).trim();
    const confidence = bestScore > 20 ? 0.91 : 0.72;

    return {
      action: 'CLICK',
      mark_id: bestElement.id,
      narration: `第${input.step_index + 1}步，请点击亮橙色框里的“${displayLabel}”`,
      confidence,
    };
  }

  private mockRecognizeAsr(input: AsrRecognizeInput, durationMs: number): AsrRecognizeResult {
    const lowerName = input.filename.toLowerCase();
    const asciiPreview = input.buffer.subarray(0, 256).toString('utf8');

    if (lowerName.includes('scan') || asciiPreview.includes('扫一扫')) {
      return { text: '我要微信扫一扫', duration_ms: durationMs };
    }
    if (lowerName.includes('video') || asciiPreview.includes('视频')) {
      return { text: '我想给孙子打视频通话', duration_ms: durationMs };
    }
    if (lowerName.includes('register') || lowerName.includes('hospital') || asciiPreview.includes('挂号')) {
      return { text: '帮我手机预约挂号', duration_ms: durationMs };
    }
    if (lowerName.includes('font') || asciiPreview.includes('字体')) {
      return { text: '帮我把微信字体调大一点', duration_ms: durationMs };
    }
    return { text: '我要微信发红包', duration_ms: durationMs };
  }
}
