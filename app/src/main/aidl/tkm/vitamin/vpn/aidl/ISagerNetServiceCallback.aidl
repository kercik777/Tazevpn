package tkm.vitamin.vpn.aidl;

import tkm.vitamin.vpn.aidl.SpeedDisplayData;
import tkm.vitamin.vpn.aidl.TrafficDataBatch;

oneway interface ISagerNetServiceCallback {
  void stateChanged(int state, String profileName, String msg);
  void cbSpeedUpdate(in SpeedDisplayData stats);
  void cbTrafficUpdate(in TrafficDataBatch stats);
  void cbSelectorUpdate(long id);
  void cbAutoSelectorUpdate(String json);
}
