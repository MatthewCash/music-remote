import type { Command, CommandResult, Snapshot } from './types.js';

/** One Firefox-owned helper. No LAN sockets or pairing credentials in the page. */
export class NativeBridge {
  ready = false;
  phones = 0;
  private port: any;
  private disposed = false;
  private retry?: ReturnType<typeof setTimeout>;
  private delay = 250;
  private startup?: ReturnType<typeof setTimeout>;
  private waiting: Promise<void>;
  private resolve: () => void;
  private reject: (error: Error) => void;
  constructor(private api: any, private config: { port: number; token: string; desktop: string },
    private handlers: { status: (error?: string) => void; ready: () => void; command: (command: Command) => void }) {}

  start(): Promise<void> {
    if (this.ready) return Promise.resolve();
    if (this.waiting) return this.waiting;
    this.waiting = new Promise((resolve, reject) => { this.resolve = resolve; this.reject = reject; });
    const waiting = this.waiting;
    this.connect();
    return waiting;
  }
  private connect() {
    if (this.disposed) return;
    let port: any;
    const lost = (message: string) => {
      if (this.port !== port || this.disposed) return;
      this.port = undefined; this.ready = false; this.phones = 0;
      clearTimeout(this.startup);
      this.reject?.(new Error(message)); this.waiting = undefined;
      this.handlers.status(message);
      try { port?.disconnect(); } catch {}
      this.retry = setTimeout(() => { this.start().catch(() => {}); }, this.delay);
      this.delay = Math.min(5000, this.delay * 2);
    };
    try {
      port = this.port = this.api.runtime.connectNative('music_remote_bridge');
      port.onMessage.addListener((message: any) => {
        if (this.port !== port || this.disposed) return;
        if (message.type === 'ready') {
          this.api.storage?.local.set({ bridgeAddresses: Array.isArray(message.addresses) ? message.addresses : [] }).catch(() => {});
          clearTimeout(this.startup);
          this.ready = true; this.delay = 250; this.resolve(); this.handlers.ready();
        } else if (message.type === 'status') {
          this.phones = message.phones; this.handlers.status();
        } else if (message.type === 'command') {
          const command = message.command as Command;
          command.expiresAt = Math.min(Number.isFinite(command.expiresAt) ? command.expiresAt : Infinity,
            Date.now() + Math.min(8000, Math.max(0, command.ttlMs)));
          this.handlers.command(command);
        }
      });
      port.onDisconnect.addListener(() => lost(this.api.runtime.lastError?.message || 'PC bridge disconnected'));
      port.postMessage({ type: 'configure', ...this.config });
      this.startup = setTimeout(() => lost('PC bridge startup timed out'), 10000);
    } catch (error) { lost(error.message); }
  }
  state(snapshot?: Snapshot, result?: CommandResult) {
    if (!this.ready) return;
    this.port.postMessage({ type: result ? 'ack' : 'state', ...(snapshot ? { snapshot,
      sampleAgeMs: Math.max(0, Date.now() - snapshot.clock.sampledAt) } : {}), ...(result ? { result } : {}) });
  }
  playerState(reason: string) {
    // Legacy helpers recognize state without a snapshot and ignore the extra field.
    if (this.ready) this.port.postMessage({ type: 'state', playerUnavailable: reason });
  }
  dispose() {
    this.disposed = true; this.ready = false;
    clearTimeout(this.retry); clearTimeout(this.startup); this.reject?.(new Error('PC bridge stopped'));
    this.port?.disconnect();
  }
}
