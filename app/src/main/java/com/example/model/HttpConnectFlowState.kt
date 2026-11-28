package com.example.model

enum class HttpConnectFlowStage {
    SOCKS5_NEGOTIATION_STARTED,
    SOCKS5_CONNECT_PARSED,
    HTTP_CONNECT_SENT,
    HTTP_RESPONSE_RECEIVED,
    ACCEPTED,
    REJECTED,
    BIDIRECTIONAL_DATA,
    CLOSED,
    FAILED
}

data class HttpConnectFlowState(
    val id: String,
    val destination: String? = null,
    val stage: HttpConnectFlowStage = HttpConnectFlowStage.SOCKS5_NEGOTIATION_STARTED,
    val httpStatusCode: Int? = null,
    val accepted: Boolean? = null,
    val uploadedBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val socksNegotiationStarted: Boolean = true,
    val socksNegotiationSucceeded: Boolean = false,
    val socksConnectParsed: Boolean = false,
    val socksConnectAccepted: Boolean = false,
    val httpConnectSent: Boolean = false,
    val httpResponseReceived: Boolean = false,
    val bidirectionalDataObserved: Boolean = false,
    val tlsClientHelloParsed: Boolean = false,
    val tlsSniHost: String? = null,
    val upstreamSocketProtected: Boolean? = null,
    val closed: Boolean = false,
    val readinessProbe: Boolean = false,
    val error: String? = null
)
