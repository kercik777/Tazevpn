package tkm.vitamin.vpn.bg.carrier

import tkm.vitamin.vpn.outbound.json.JsonInput

internal object NativeSessionPolicy {
    fun shutdownGraceMs(kind: CarrierKind) = when(kind) { CarrierKind.SSTP -> 3_000L; else -> 1_000L }

    fun startupTimeoutMs(kind:CarrierKind,requested:Long):Long = when(kind) {
        // DNS tunnels measure MTU and handshake query by query; S3 Bypass waits for the bucket.
        CarrierKind.DNSTT,CarrierKind.VAYDNS,CarrierKind.SLIPSTREAM,CarrierKind.MASTERDNS,CarrierKind.COTTENDNS,CarrierKind.SOAR,CarrierKind.S3BYPASS,CarrierKind.AIVPN,CarrierKind.SSTP -> requested.coerceAtLeast(120_000L)
        else -> requested
    }

    fun sharesRemoteSession(firstKind:CarrierKind,first:String,secondKind:CarrierKind,second:String):Boolean {
        if(firstKind==CarrierKind.OPENFLUX && secondKind==CarrierKind.OPENFLUX) {
            // An OpenFlux exit serves one client at a time: a second one on any shared carrier takes the session over.
            fun carriers(json:String)=JsonInput.parseObject(json).array("transports")
                .filterIsInstance<tkm.vitamin.vpn.outbound.json.JsonObject>()
                .map { it.string("type")+" "+it.string(if(it.string("type")=="direct") "dial" else "url").trim() }.toSet()
            return carriers(first).intersect(carriers(second)).isNotEmpty()
        }
        if(firstKind==CarrierKind.OPENFLUXKEY && secondKind==CarrierKind.OPENFLUXKEY) {
            // One board or document carries one client of the fork's exit.
            fun documents(json:String)=JsonInput.parseObject(json).let { (it.array("doc_urls").strings()+it.string("doc_url")).filter(String::isNotBlank).toSet() }
            return documents(first).intersect(documents(second)).isNotEmpty()
        }
        if(firstKind==CarrierKind.SSTP && secondKind==CarrierKind.SSTP) {
            val a=JsonInput.parseObject(first);val b=JsonInput.parseObject(second)
            return a.string("server").isNotBlank() && a.string("server")==b.string("server") &&
                a.int("server_port")==b.int("server_port") && a.string("username")==b.string("username")
        }
        return false
    }
    fun startupFailure(line:String):String? = when {
        line.startsWith("Soar:") -> "Ошибка Soar: " + line.substringAfter("Soar:").trim()
        line.contains("SSTP_AUTH_FAILED") -> "Сервер SSTP отклонил авторизацию: проверьте имя пользователя и пароль"
        line.contains("SSTP_TLS_FAILED") -> "Ошибка TLS SSTP: проверьте сертификат сервера и SNI"
        line.contains("FATAL_SSTP:") -> "Ошибка SSTP: " + line.substringAfter("FATAL_SSTP:").trim()
        line.contains("SSTP connection failed:") -> "Ошибка SSTP: " + line.substringAfter("SSTP connection failed:").trim()
        line.contains("SSTP configuration error:") -> "Ошибка SSTP: " + line.substringAfter("SSTP configuration error:").trim()
        line.contains("SSTP virtualNet error:") -> "Ошибка SSTP: " + line.substringAfter("SSTP virtualNet error:").trim()
        else -> null
    }
}
