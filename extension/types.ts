export interface Peer { url: string; token: string }
export interface Command {
  id: string;
  op: 'PLAY' | 'SKIP_NEXT' | 'SKIP_PREVIOUS' | 'SEEK' | 'REMOVE' | 'MOVE' | 'ADD' | 'PLAY_NEXT' | 'VOLUME';
  ttlMs: number;
  expiresAt?: number;
  playing?: boolean;
  videoId?: string;
  playlistId?: string;
  params?: string;
  index?: number;
  item?: string;
  target?: string;
  position?: number;
  revision?: string;
  delta?: number;
}
export interface VolumeState { available: boolean; level?: number; muted?: boolean }
export interface CommandResult { id: string; ok: boolean; error?: string; volume?: VolumeState }
export interface Snapshot {
  items: any[];
  revision: string;
  queuePending?: boolean;
  queueWarning?: string;
  volume?: VolumeState;
  clock: { sampledAt: number; [key: string]: any };
  [key: string]: any;
}
