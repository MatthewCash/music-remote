// Browser APIs and undocumented YTM objects are dynamic boundaries. Protocol
// messages and extension-owned state are typed separately in types.ts.
declare var browser: any;
declare var chrome: any;
interface Window {
  __musicRemoteAdapter?: any;
  __musicRemoteInactivity?: { scan: () => void; pauseRequested: boolean };
  __musicRemoteSidePanel?: boolean;
}
declare var __musicRemoteHeartbeat: boolean | undefined;
