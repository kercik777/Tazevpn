package tkm.vitamin.vpn.aidl;

import tkm.vitamin.vpn.bg.test.ChainStepReport;

// The verdicts of ICoreService.startChainStepTest, delivered once when the test is over (stopped included).
oneway interface IChainStepCallback {
  void onDone(in ChainStepReport report);
}
