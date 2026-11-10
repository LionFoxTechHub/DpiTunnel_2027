package com.example.tunnel.nativecore

/** Builds the Hev 2.19.3 YAML schema for an Android-owned TUN descriptor. */
object HevSocksConfigBuilder {
    const val MAPPED_DNS_SERVER = "198.18.0.2"

    fun build(mtu: Int, socksPort: Int): String {
        require(mtu in 576..9000) { "MTU must be between 576 and 9000" }
        require(socksPort in 1..65535) { "SOCKS port must be between 1 and 65535" }

        return """
            |tunnel:
            |  name: tun0
            |  mtu: $mtu
            |  multi-queue: false
            |  ipv4: 10.8.0.2
            |  icmp: 'off'
            |socks5:
            |  port: $socksPort
            |  address: 127.0.0.1
            |  udp: 'udp'
            |  pipeline: false
            |mapdns:
            |  address: $MAPPED_DNS_SERVER
            |  port: 53
            |  network: 100.64.0.0
            |  netmask: 255.192.0.0
            |  cache-size: 10000
            |misc:
            |  connect-timeout: 10000
            |  tcp-read-write-timeout: 300000
            |  log-level: warn
            |""".trimMargin()
    }
}
