package tkm.vitamin.vpn.aidl;

import tkm.vitamin.vpn.aidl.IChainStepCallback;
import tkm.vitamin.vpn.aidl.ISubscriptionCallback;
import tkm.vitamin.vpn.aidl.ITestSessionCallback;
import tkm.vitamin.vpn.bg.test.TestSpec;

interface ICoreService {
  // Test sessions: returns the session id, -1 while another session runs; stopTests stops the running one.
  int startTest(in TestSpec spec, ITestSessionCallback cb);
  void stopTests();
  int runningTestSession();
  boolean startChainStepTest(in long[] hops, long gid, IChainStepCallback cb);
  void stopChainStepTest();

  // Subscriptions (desktop GroupUpdater queue).
  void refreshGroup(long gid, boolean showDiff);
  void refreshAll(boolean onlyAllowed);
  long subscribeUrl(String url, String name, boolean autoUpdate, boolean allowInsecureRequests);
  void importUrl(String url, long gid);
  void importFile(String path, long gid);
  String groupAction(long gid, String action);
  // Resolve Domain for the given profiles, queued like groupAction; returns the report text.
  String resolveProfiles(in long[] ids);
  void registerSubscriptionCallback(ISubscriptionCallback cb);
  void unregisterSubscriptionCallback(ISubscriptionCallback cb);

  // WARP: blocks up to 10 s + 10 s per API host; returns JSON (see WarpRegistration).
  String warpRegister(String tunnelType, String proxy, in String[] apiHosts, boolean useCurrent,
      boolean tlsFragment, boolean tlsRecordFragment, String tlsFragmentFallbackDelay);
  // CheckWarp: opens a page through an unsaved WARP, behind serverId when it is > 0; returns {"latency","error"}.
  String checkWarp(String type, String json, long serverId, String checkId);
  // The same check for many candidates in one probe build; returns {"results":[{"index","latency","error"}]}.
  String checkWarpMany(String requestsJson, String checkId);
  void stopWarpCheck(String checkId);
  String testRoute(String requestJson);

  // Bounded IP scan chunks use the running core's protected physical egress; payloads/results are JSON.
  String scanProbe(String sessionId, String requestJson);
  String queryScan(String sessionId, long afterSeq);
  void stopScan(String sessionId);
  String scanCheckNetwork(String targetsJson, long timeoutMs);

  // AmneziaWG I1..I5 from a QUIC handshake to domain, built offline; returns JSON (see QuicSignature).
  String genQuicSignature(String domain);

  // CPU and heap profile of :bg: blocks for the window (at most 60 s) or until stopDiagnostics and writes the zip to
  // outputPath; returns "" or the error (see CoreDiagnostics).
  String captureDiagnostics(int durationMs, boolean contention, boolean trace, in String[] attachmentPaths, String outputPath);
  void stopDiagnostics();

  // The core's service check definitions, as ParseServiceChecks' JSON (the UI process has no core).
  String describeServiceChecks();
}
