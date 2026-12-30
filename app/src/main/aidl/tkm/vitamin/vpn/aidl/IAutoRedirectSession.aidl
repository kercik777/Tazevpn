package tkm.vitamin.vpn.aidl;

interface IAutoRedirectSession {
    void close() = 1;
    void updateRouteAddressSet() = 2;
}
