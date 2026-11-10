# Phase 1A — Real Android Device Validation Plan

## 1. Test Scenarios for Physical Device Deployment
1. **VPN Permission & TUN Creation:** Prompt user for VPN service permission, verify TUN interface establishment (`10.8.0.2/24`, MTU 1400) and `addDisallowedApplication` loop prevention.
2. **HTTP Proxy Authentication & CONNECT:** Test connection against a real HTTP proxy with/without Basic Auth, verifying successful `CONNECT` handshake (`200..299` status).
3. **Upstream TCP Traffic & DNS:** Verify TCP connectivity, DNS resolution, and traffic flow through the tunnel.
4. **UDP Limitations:** Verify UDP behavior against documented SOCKS5 CONNECT limitations (UDP traffic over HTTP proxy gateway will fail without UDP ASSOCIATE).
5. **TX/RX Traffic Counters:** Verify real-time statistics polling via `HevTunBridge.stats()` and telemetry loop updates.
6. **Network Switching & Recovery:** Test behavior when physical network is lost (`handleNetworkLost`) and re-established (`handleNetworkAvailable`).
7. **Repeated Start/Stop & Cleanup:** Test starting, stopping, and restarting tunnels repeatedly to ensure zero resource leaks, closed TUN descriptors, and clean native shutdown.
