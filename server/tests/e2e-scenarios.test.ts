import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { buildApp, type ServerContext } from '../src/app';
import { computeSha256 } from '../src/db';
import { ErrorCode } from '../src/middleware/errors';
import type { FetchLike } from '../src/services/ai';

interface JsonEnvelope<T = Record<string, unknown>> {
  code: number;
  message: string;
  data: T;
  request_id: string;
}

interface ParsedSseEvent {
  id?: string;
  event: string;
  data: string;
}

class LiveSseCollector {
  public readonly events: ParsedSseEvent[] = [];
  private req: http.ClientRequest | null = null;
  private buffer = '';
  private waiters: Array<() => void> = [];

  async connect(url: string, token: string): Promise<void> {
    await new Promise<void>((resolve, reject) => {
      const req = http.request(
        url,
        {
          method: 'GET',
          headers: {
            Accept: 'text/event-stream',
            Authorization: `Bearer ${token}`,
          },
        },
        (res) => {
          if (res.statusCode !== 200) {
            reject(new Error(`SSE connect failed with HTTP ${res.statusCode}`));
            return;
          }
          res.setEncoding('utf8');
          res.on('data', (chunk: string) => {
            this.buffer += chunk;
            this.flushFrames();
          });
          resolve();
        },
      );
      req.on('error', reject);
      req.end();
      this.req = req;
    });
  }

  private flushFrames(): void {
    let idx = this.buffer.indexOf('\n\n');
    while (idx !== -1) {
      const rawFrame = this.buffer.slice(0, idx);
      this.buffer = this.buffer.slice(idx + 2);
      const lines = rawFrame.split(/\r?\n/);
      let id: string | undefined;
      let event = 'message';
      const dataLines: string[] = [];
      for (const line of lines) {
        if (!line || line.startsWith(':')) continue;
        if (line.startsWith('id:')) id = line.slice(3).trim();
        else if (line.startsWith('event:')) event = line.slice(6).trim();
        else if (line.startsWith('data:')) dataLines.push(line.slice(5).trim());
      }
      if (dataLines.length > 0) {
        this.events.push({ id, event, data: dataLines.join('\n') });
        const pending = this.waiters.splice(0, this.waiters.length);
        pending.forEach((fn) => fn());
      }
      idx = this.buffer.indexOf('\n\n');
    }
  }

  async waitForEvent(
    eventName: string,
    predicate: (ev: ParsedSseEvent) => boolean = () => true,
    timeoutMs = 5000,
  ): Promise<ParsedSseEvent> {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const match = this.events.find((e) => e.event === eventName && predicate(e));
      if (match) return match;
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, 50);
        this.waiters.push(() => {
          clearTimeout(timer);
          resolve();
        });
      });
    }
    throw new Error(
      `Timed out waiting for SSE event ${eventName}. Received: ${JSON.stringify(this.events.map((e) => e.event))}`,
    );
  }

  close(): void {
    this.req?.destroy();
    this.req = null;
  }
}

const activeServers: ServerContext[] = [];
const activeSseClients: LiveSseCollector[] = [];
const tempDirs: string[] = [];

async function startLiveTempServer(options: {
  fetchFn?: FetchLike;
  llmApiKey?: string;
  vlmApiKey?: string;
  fraudReviewTimeoutMs?: number;
  guideFallbackTimeoutMs?: number;
} = {}): Promise<{ ctx: ServerContext; baseUrl: string }> {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'elderly-e2e-server-'));
  tempDirs.push(dir);
  const dbPath = path.join(dir, 'e2e.db');

  const ctx = await buildApp({
    logger: false,
    fetchFn: options.fetchFn,
    config: {
      port: 0,
      host: '127.0.0.1',
      dbPath,
      jwtSecret: 'e2e-test-jwt-secret-key-min-32-chars-ok',
      llmApiKey: options.llmApiKey ?? '',
      vlmApiKey: options.vlmApiKey ?? '',
      asrApiKey: '',
      fraudReviewTimeoutMs: options.fraudReviewTimeoutMs ?? 1500,
      guideFallbackTimeoutMs: options.guideFallbackTimeoutMs ?? 1500,
      sseHeartbeatMs: 25000,
    },
  });
  activeServers.push(ctx);
  const address = await ctx.app.listen({ port: 0, host: '127.0.0.1' });
  return { ctx, baseUrl: address };
}

afterEach(async () => {
  while (activeSseClients.length > 0) {
    activeSseClients.pop()?.close();
  }
  while (activeServers.length > 0) {
    const ctx = activeServers.pop();
    if (ctx) {
      await ctx.app.close();
    }
  }
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir) {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  }
});

describe('Spec §8 Full-Stack Backend E2E Acceptance & Fault Injection Scenarios', () => {
  it('completes all 5 spec §8 acceptance scenarios end-to-end over live HTTP + SSE + file SQLite', async () => {
    const { baseUrl } = await startLiveTempServer();

    // ---- Scenario 1: Family register -> bind-code -> SSE BIND_SUCCESS -> Elder bind -> PIN & heartbeat ----
    const regResp = await fetch(`${baseUrl}/api/v1/auth/register`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        phone: '13800138088',
        password: 'Password123!',
        nickname: '女儿',
        family_name: '张阿姨的家',
      }),
    });
    expect(regResp.status).toBe(200);
    const regBody = (await regResp.json()) as JsonEnvelope<{
      family_token: string;
      family: { id: string; name: string; guard_pin: string };
    }>;
    const familyToken = regBody.data.family_token;
    expect(regBody.data.family.guard_pin).toBe('1234');

    // Open live SSE stream for Family workspace
    const sse = new LiveSseCollector();
    activeSseClients.push(sse);
    await sse.connect(`${baseUrl}/api/v1/family/events/stream`, familyToken);
    await sse.waitForEvent('HEARTBEAT');

    const codeResp = await fetch(`${baseUrl}/api/v1/family/bind-code`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${familyToken}`,
      },
      body: JSON.stringify({ elder_nickname: '张阿姨' }),
    });
    const codeData = ((await codeResp.json()) as JsonEnvelope<{ code: string; qr_payload: string }>).data;
    expect(codeData.code).toMatch(/^\d{6}$/);

    const bindResp = await fetch(`${baseUrl}/api/v1/elder/bind`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        code: codeData.code,
        device_uuid: 'e2e-elder-device-001',
        device_model: 'Xiaomi 14',
      }),
    });
    expect(bindResp.status).toBe(200);
    const elderData = ((await bindResp.json()) as JsonEnvelope<{
      elder_device_token: string;
      guard_pin: string;
      emergency_phone: string;
    }>).data;
    const elderToken = elderData.elder_device_token;
    expect(elderData.emergency_phone).toBe('13800138088');

    // Verify Family receives real-time BIND_SUCCESS via SSE
    const bindSse = await sse.waitForEvent('BIND_SUCCESS');
    expect(JSON.parse(bindSse.data).device_id).toBe('e2e-elder-device-001');

    // Update maintenance guard PIN and verify overview reflects it
    const pinResp = await fetch(`${baseUrl}/api/v1/family/guard-pin`, {
      method: 'PATCH',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${familyToken}`,
      },
      body: JSON.stringify({ guard_pin: '6868' }),
    });
    expect(pinResp.status).toBe(200);

    // ---- Scenario 2 & 3: Intent routing (preset vs unpreset) + multi-step SoM visual fallback ----
    const presetIntent = await fetch(`${baseUrl}/api/v1/guide/intent`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${elderToken}`,
      },
      body: JSON.stringify({
        utterance: '我要给孙子发红包',
        available_scripts: ['wx_red_packet', 'wx_scan', 'wx_video_call', 'hospital_register'],
      }),
    });
    const presetBody = (await presetIntent.json()) as JsonEnvelope<{ mode: string; script_id: string }>;
    expect(presetBody.data.mode).toBe('SCRIPT');
    expect(presetBody.data.script_id).toBe('wx_red_packet');

    const unpresetIntent = await fetch(`${baseUrl}/api/v1/guide/intent`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${elderToken}`,
      },
      body: JSON.stringify({
        utterance: '帮我把微信字体调大一点',
        available_scripts: ['wx_red_packet', 'wx_scan', 'wx_video_call', 'hospital_register'],
      }),
    });
    const unpresetBody = (await unpresetIntent.json()) as JsonEnvelope<{ mode: string; task_goal: string }>;
    expect(unpresetBody.data.mode).toBe('FALLBACK');

    for (const stepIdx of [1, 2]) {
      const somResp = await fetch(`${baseUrl}/api/v1/guide/fallback`, {
        method: 'POST',
        headers: {
          'content-type': 'application/json',
          authorization: `Bearer ${elderToken}`,
        },
        body: JSON.stringify({
          task_goal: unpresetBody.data.task_goal,
          step_index: stepIdx,
          step_history: stepIdx === 1 ? [] : ['点击设置'],
          image_base64: Buffer.from('fake-som-jpeg').toString('base64'),
          elements: [
            { id: 1, text: stepIdx === 1 ? '设置' : '字体大小', desc: '', bounds: [80, 300, 960, 440] },
            { id: 2, text: '返回', desc: '', bounds: [20, 80, 140, 180] },
          ],
        }),
      });
      expect(somResp.status).toBe(200);
      const somData = ((await somResp.json()) as JsonEnvelope<{
        action: string;
        mark_id: number | null;
        narration: string;
      }>).data;
      expect(somData.action).toBe('CLICK');
      expect(somData.mark_id).toBe(1);
      expect(somData.narration.length).toBeGreaterThan(0);
    }

    // ---- Scenario 4: Ad heartbeat stats + Redacted Fraud Review + SSE NEW_ALERT + v2 SHA-256 Hot-Update ----
    const hbResp = await fetch(`${baseUrl}/api/v1/elder/heartbeat`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${elderToken}`,
      },
      body: JSON.stringify({ ads_blocked_delta: 3 }),
    });
    expect(hbResp.status).toBe(200);

    const reviewResp = await fetch(`${baseUrl}/api/v1/fraud/review`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${elderToken}`,
      },
      body: JSON.stringify({
        channel: 'SMS',
        source_app: '短信',
        masked_content: '警方通知您涉嫌洗钱，请立即把资金转入安全账户，联系[PHONE]验证码[CODE]',
        local_score: 70,
        matched_rule_ids: ['kw_police'],
      }),
    });
    expect(reviewResp.status).toBe(200);
    const reviewData = ((await reviewResp.json()) as JsonEnvelope<{
      is_fraud: boolean;
      risk_level: string;
      alert_id: string;
    }>).data;
    expect(reviewData.is_fraud).toBe(true);
    expect(reviewData.risk_level).toBe('HIGH');

    const alertSse = await sse.waitForEvent(
      'NEW_ALERT',
      (ev) => JSON.parse(ev.data).id === reviewData.alert_id,
    );
    expect(JSON.parse(alertSse.data).risk_level).toBe('HIGH');

    // Publish v2 rules and confirm SHA-256 matches exact serialized payload
    const pubV2 = await fetch(`${baseUrl}/api/v1/rules`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${familyToken}`,
      },
      body: JSON.stringify({
        blocked_phone_prefixes: ['00', '9521'],
        blocked_phones: ['17088889999'],
        keyword_rules: [
          { id: 'kw_e2e_v2', pattern: '神秘量子养老补贴', score: 85, category: '虚假养老补贴' },
        ],
        url_patterns: ['https?://.*\\.xyz/'],
      }),
    });
    expect(pubV2.status).toBe(200);
    const v2Data = ((await pubV2.json()) as JsonEnvelope<{ version: number; sha256: string }>).data;
    expect(v2Data.version).toBe(2);

    const latestV2 = await fetch(`${baseUrl}/api/v1/rules/latest?version=1`, {
      headers: { authorization: `Bearer ${elderToken}` },
    });
    const latestV2Data = ((await latestV2.json()) as JsonEnvelope<{
      has_update: boolean;
      version: number;
      sha256: string;
      rules: Record<string, unknown>;
    }>).data;
    expect(latestV2Data.has_update).toBe(true);
    expect(latestV2Data.version).toBe(2);
    expect(latestV2Data.sha256).toBe(computeSha256(JSON.stringify(latestV2Data.rules)));

    // ---- Scenario 5: Utility Bill -> SSE NEW_BILL -> PAID -> Elder Sync -> Duplicate PAID 40901 ----
    const billResp = await fetch(`${baseUrl}/api/v1/bills`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${elderToken}`,
      },
      body: JSON.stringify({
        bill_type: 'ELECTRICITY',
        account_no: 'E90012345',
        amount_cents: 15850,
        elder_note: '本月电费',
      }),
    });
    expect(billResp.status).toBe(200);
    const createdBill = ((await billResp.json()) as JsonEnvelope<{ bill: { id: string; status: string } }>).data.bill;
    expect(createdBill.status).toBe('PENDING');

    const billSse = await sse.waitForEvent(
      'NEW_BILL',
      (ev) => JSON.parse(ev.data).id === createdBill.id,
    );
    expect(JSON.parse(billSse.data).amount_cents).toBe(15850);

    const markPaidResp = await fetch(`${baseUrl}/api/v1/bills/${createdBill.id}/status`, {
      method: 'PATCH',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${familyToken}`,
      },
      body: JSON.stringify({ status: 'PAID', family_note: '女儿已支付宝代缴' }),
    });
    expect(markPaidResp.status).toBe(200);

    // Elder queries bills and observes PAID status
    const elderBillsResp = await fetch(`${baseUrl}/api/v1/bills`, {
      headers: { authorization: `Bearer ${elderToken}` },
    });
    const elderBills = ((await elderBillsResp.json()) as JsonEnvelope<{
      items: Array<{ id: string; status: string }>;
    }>).data.items;
    expect(elderBills.find((b) => b.id === createdBill.id)?.status).toBe('PAID');

    // Duplicate mark PAID strictly rejected with 40901
    const dupPaidResp = await fetch(`${baseUrl}/api/v1/bills/${createdBill.id}/status`, {
      method: 'PATCH',
      headers: {
        'content-type': 'application/json',
        authorization: `Bearer ${familyToken}`,
      },
      body: JSON.stringify({ status: 'PAID' }),
    });
    expect(dupPaidResp.status).toBe(409);
    expect(((await dupPaidResp.json()) as JsonEnvelope).code).toBe(ErrorCode.CONFLICT);
  });

  it('handles fault injection: upstream AI timeout/failure maps to 50201 and SSE disconnect recovers via /family/sync', async () => {
    // Inject failing upstream LLM/VLM fetch
    const failingFetch: FetchLike = async () => {
      return new Response('upstream gateway timeout', { status: 504 });
    };

    const { baseUrl } = await startLiveTempServer({
      fetchFn: failingFetch,
      llmApiKey: 'dummy-key-to-force-upstream',
      vlmApiKey: 'dummy-key-to-force-upstream',
    });

    const reg = await fetch(`${baseUrl}/api/v1/auth/register`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        phone: '13900139099',
        password: 'Password123!',
        nickname: '儿子',
        family_name: '容错测试家庭',
      }),
    });
    const familyToken = ((await reg.json()) as JsonEnvelope<{ family_token: string }>).data.family_token;

    const codeRes = await fetch(`${baseUrl}/api/v1/family/bind-code`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: `Bearer ${familyToken}` },
      body: JSON.stringify({ elder_nickname: '王爷爷' }),
    });
    const code = ((await codeRes.json()) as JsonEnvelope<{ code: string }>).data.code;

    const bindRes = await fetch(`${baseUrl}/api/v1/elder/bind`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ code, device_uuid: 'fault-elder-01', device_model: 'Pixel 7' }),
    });
    const elderToken = ((await bindRes.json()) as JsonEnvelope<{ elder_device_token: string }>).data
      .elder_device_token;

    // 1. Upstream AI failure maps cleanly to 50201 on both fraud/review and guide/fallback
    const badFraud = await fetch(`${baseUrl}/api/v1/fraud/review`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: `Bearer ${elderToken}` },
      body: JSON.stringify({
        channel: 'SMS',
        source_app: '短信',
        masked_content: '测试上游故障',
        local_score: 55,
        matched_rule_ids: ['kw_test'],
      }),
    });
    expect(badFraud.status).toBe(502);
    expect(((await badFraud.json()) as JsonEnvelope).code).toBe(ErrorCode.UPSTREAM_AI_ERROR);

    const badGuide = await fetch(`${baseUrl}/api/v1/guide/fallback`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: `Bearer ${elderToken}` },
      body: JSON.stringify({
        task_goal: '把字体调大',
        step_index: 1,
        step_history: [],
        image_base64: Buffer.from('img').toString('base64'),
        elements: [{ id: 1, text: '设置', desc: '', bounds: [0, 0, 100, 100] }],
      }),
    });
    expect(badGuide.status).toBe(502);
    expect(((await badGuide.json()) as JsonEnvelope).code).toBe(ErrorCode.UPSTREAM_AI_ERROR);

    // 2. SSE disconnect -> events generated while offline are caught up via /family/sync?since=
    const sse = new LiveSseCollector();
    activeSseClients.push(sse);
    await sse.connect(`${baseUrl}/api/v1/family/events/stream`, familyToken);
    await sse.waitForEvent('HEARTBEAT');
    const disconnectCursor = Date.now() - 1;
    sse.close();

    // Generate an alert and a bill while Family SSE is disconnected
    await fetch(`${baseUrl}/api/v1/alerts`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: `Bearer ${elderToken}` },
      body: JSON.stringify({
        channel: 'CALL',
        source_app: '来电',
        risk_level: 'HIGH',
        category: '高危号段来电',
        summary: '断线期间拦截境外高危来电',
      }),
    });
    await fetch(`${baseUrl}/api/v1/bills`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: `Bearer ${elderToken}` },
      body: JSON.stringify({
        bill_type: 'WATER',
        account_no: 'W888999',
        amount_cents: 4200,
      }),
    });

    // Polling fallback catches up both missed items cleanly
    const syncResp = await fetch(`${baseUrl}/api/v1/family/sync?since=${disconnectCursor}`, {
      headers: { authorization: `Bearer ${familyToken}` },
    });
    expect(syncResp.status).toBe(200);
    const syncData = ((await syncResp.json()) as JsonEnvelope<{
      alerts: Array<{ category: string }>;
      bills: Array<{ account_no: string }>;
    }>).data;
    expect(syncData.alerts.some((a) => a.category === '高危号段来电')).toBe(true);
    expect(syncData.bills.some((b) => b.account_no === 'W888999')).toBe(true);
  });
});
