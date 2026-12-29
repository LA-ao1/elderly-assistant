import crypto from 'node:crypto';
import type { FastifyReply } from 'fastify';

export type SseEventType = 'NEW_ALERT' | 'NEW_BILL' | 'BIND_SUCCESS' | 'HEARTBEAT';

interface SseClient {
  id: string;
  familyId: string;
  reply: FastifyReply;
  timer: NodeJS.Timeout;
  closed: boolean;
}

export class SseManager {
  private readonly clientsByFamily = new Map<string, Set<SseClient>>();
  private readonly heartbeatMs: number;

  constructor(heartbeatMs = 25000) {
    this.heartbeatMs = heartbeatMs;
  }

  public addClient(familyId: string, reply: FastifyReply): void {
    const raw = reply.raw;
    const existingHeaders = reply.getHeaders();
    const headers: Record<string, string | number | string[]> = {};
    for (const [k, v] of Object.entries(existingHeaders)) {
      if (v !== undefined) {
        headers[k] = v as string | number | string[];
      }
    }
    headers['content-type'] = 'text/event-stream; charset=utf-8';
    headers['cache-control'] = 'no-cache, no-transform';
    headers['connection'] = 'keep-alive';
    headers['x-accel-buffering'] = 'no';

    reply.hijack();
    raw.writeHead(200, headers);
    raw.flushHeaders?.();

    const clientId = crypto.randomUUID();
    const client: SseClient = {
      id: clientId,
      familyId,
      reply,
      closed: false,
      timer: setInterval(() => {
        if (client.closed || raw.destroyed || raw.writableEnded) {
          this.removeClient(client);
          return;
        }
        try {
          raw.write(`: keepalive ${Date.now()}\n`);
          this.writeEvent(client, 'HEARTBEAT', { server_time: Date.now() });
        } catch {
          this.removeClient(client);
        }
      }, this.heartbeatMs),
    };

    // Unref timer so stray connections never block process exit
    client.timer.unref?.();

    let familyClients = this.clientsByFamily.get(familyId);
    if (!familyClients) {
      familyClients = new Set<SseClient>();
      this.clientsByFamily.set(familyId, familyClients);
    }
    familyClients.add(client);

    // Emit initial keepalive comment + HEARTBEAT frame so client confirms stream open
    raw.write(`: connected ${clientId}\n`);
    this.writeEvent(client, 'HEARTBEAT', { server_time: Date.now() });

    const cleanup = () => this.removeClient(client);
    raw.on('close', cleanup);
    raw.on('error', cleanup);
  }

  public emit(familyId: string, event: SseEventType, data: unknown): number {
    const familyClients = this.clientsByFamily.get(familyId);
    if (!familyClients || familyClients.size === 0) {
      return 0;
    }
    let delivered = 0;
    for (const client of Array.from(familyClients)) {
      if (client.closed || client.reply.raw.destroyed || client.reply.raw.writableEnded) {
        this.removeClient(client);
        continue;
      }
      try {
        this.writeEvent(client, event, data);
        delivered += 1;
      } catch {
        this.removeClient(client);
      }
    }
    return delivered;
  }

  public getConnectionCount(familyId?: string): number {
    if (familyId) {
      return this.clientsByFamily.get(familyId)?.size ?? 0;
    }
    let total = 0;
    for (const set of this.clientsByFamily.values()) {
      total += set.size;
    }
    return total;
  }

  public closeAll(): void {
    for (const set of this.clientsByFamily.values()) {
      for (const client of Array.from(set)) {
        clearInterval(client.timer);
        client.closed = true;
        try {
          if (!client.reply.raw.writableEnded) {
            client.reply.raw.end();
          }
        } catch {
          // ignore close errors
        }
      }
    }
    this.clientsByFamily.clear();
  }

  private writeEvent(client: SseClient, event: SseEventType, data: unknown): void {
    const eventId = `${Date.now()}_${crypto.randomBytes(3).toString('hex')}`;
    const payload = `id: ${eventId}\nevent: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
    client.reply.raw.write(payload);
  }

  private removeClient(client: SseClient): void {
    if (client.closed) return;
    client.closed = true;
    clearInterval(client.timer);
    const set = this.clientsByFamily.get(client.familyId);
    if (set) {
      set.delete(client);
      if (set.size === 0) {
        this.clientsByFamily.delete(client.familyId);
      }
    }
  }
}
