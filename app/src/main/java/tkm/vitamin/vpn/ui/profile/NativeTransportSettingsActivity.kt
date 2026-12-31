package tkm.vitamin.vpn.ui.profile

import android.os.Bundle
import android.text.InputType
import android.widget.Toast
import androidx.preference.*
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.OutboundFactory
import tkm.vitamin.vpn.outbound.json.*
import tkm.vitamin.vpn.bg.carrier.NativeCarrier
import tkm.vitamin.vpn.bg.carrier.CarrierBridgeCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.ui.SimpleMenuPreference
import tkm.vitamin.vpn.ui.AnchoredTextPreference
import tkm.vitamin.vpn.R

/** MasterDnsVPN client keys with a field of their own (the original client_config); empty keeps the engine's default. */
private val MASTERDNS_FIELDS=listOf("RESOLVER_BALANCING_STRATEGY","PACKET_DUPLICATION_COUNT","SETUP_PACKET_DUPLICATION_COUNT",
    "UPLOAD_COMPRESSION_TYPE","DOWNLOAD_COMPRESSION_TYPE","BASE_ENCODE_DATA","MIN_UPLOAD_MTU","MAX_UPLOAD_MTU","MIN_DOWNLOAD_MTU","MAX_DOWNLOAD_MTU")

/** Typed controls edit the exported document, preserving unrecognized members. */
class NativeTransportSettingsActivity : ProfileSettingsActivity<Outbound>() {
    override fun createEntity(): Outbound = OutboundFactory.newByType(intent.getStringExtra("qmobileProfileType") ?: proxyEntity?.type ?: "openflux")
    private fun cache(path: String) = "native.$path"
    private var document = JsonObject()
    private val fields = linkedMapOf<String, Any>()
    private var captchaController: tkm.vitamin.vpn.ui.MobileCaptchaController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captchaController=tkm.vitamin.vpn.ui.MobileCaptchaController(this)
    }

    override fun onDestroy() {
        captchaController?.close()
        super.onDestroy()
    }

    override fun Outbound.init() {
        document = exportToJson().copy()
        fields.clear()
        if(type == "olcrtc") {
            for((key,value) in mapOf("provider" to "jitsi","transport" to "datachannel","room" to "","key" to "","token" to "","channel" to "","dns" to "8.8.8.8:53"))
                if(!document.contains(key)) document[key]=value
            val options=document.obj("options")
            for((key,value) in optionDefaults)
                if(!options.contains(key)) options[key]=value
            document["options"]=options
        }
        // A new profile is a Session; an imported one keeps exactly what its link says.
        if(type == "openflux" && document.array("transports").isEmpty()) {
            for((key,value) in mapOf("secret" to "","negotiate" to true))
                if(!document.contains(key)) document[key]=value
        }
        if(type == "openflux" && !document.contains("context")) document["context"]=""
        if(type == "openfluxkey")
            for((key,value) in mapOf("transport" to "boards","doc_url" to "","key_token" to "","e2e_encryption" to false))
                if(!document.contains(key)) document[key]=value
        if(type in dnsTypes) {
            val defaults=linkedMapOf<String,Any>("domain" to "","resolvers" to JsonArray())
            when(type) {
                "dnstt" -> defaults["pubkey"]=""
                "vaydns" -> defaults.putAll(mapOf("pubkey" to "","record_type" to "txt","dnstt_compat" to false,"clientid_size" to 2,"idle_timeout" to "","keepalive" to ""))
                "slipstream" -> defaults.putAll(mapOf("cert" to "","authoritative" to false,"congestion_control" to "bbr","keep_alive_interval" to 400))
                "masterdns","cottendns" -> defaults.putAll(mapOf("mkey" to "","encryption" to 1))
                "soar" -> defaults["pubkey"]=""
            }
            for((key,value) in defaults) if(!document.contains(key)) document[key]=value
            if(type=="masterdns" && !document.contains("options")) document["options"]=JsonObject()
            if(type=="soar") {
                // The advanced Soar settings of an imported profile stay as they came.
                val soar=document.obj("soar")
                for((key,value) in mapOf("discovery" to true,"country" to "IR")) if(!soar.contains(key)) soar[key]=value
                document["soar"]=soar
            }
            if(type=="cottendns") {
                // The other WhiteDNS settings of an imported profile stay as they came.
                val cotten=document.obj("cotten")
                val preset=cotten.string("configPreset").trim().lowercase()
                cotten["configPreset"]=if(preset in tkm.vitamin.vpn.outbound.types.DnsTunnel.COTTEN_PRESETS) preset else "default"
                document["cotten"]=cotten
            }
            if(!tkm.vitamin.vpn.outbound.types.DnsTunnel.keyed(type)) {
                val backend=document.obj("backend")
                for(key in listOf("user","password","pk","method")) if(!backend.contains(key)) backend[key]=""
                document["backend"]=backend
            }
        }
        if (type in listOf("l2tp", "ikev2") && !document.contains("server_port")) document["server_port"] = 500
        if(type == "sstp") {
            for((key,value) in mapOf("server" to "","server_port" to 443,"username" to "","password" to "","sni" to "","allow_insecure" to false,"use_server_dns" to false))
                if(!document.contains(key)) document[key]=value
        }
        if(type == "s3bypass") {
            val storage=document.obj("storage")
            for(key in listOf("endpoint","region","bucket","prefix","accessKey","secretKey")) if(!storage.contains(key)) storage[key]=""
            if(!storage.contains("sessionsDir")) storage["sessionsDir"]="sessions"
            document["storage"]=storage
            // The original app's client tuning (its server side uses 20 ms, 300 s and 2 MB).
            val tuning=document.obj("tuning")
            for((key,value) in mapOf("pollIntervalMs" to 100,"writeIntervalMs" to 80,"idleTimeoutSec" to 3600,"maxFileSizeBytes" to 16777216))
                if(!tuning.contains(key)) tuning[key]=value
            document["tuning"]=tuning
        }
        if(type == "aivpn")
            for((key,value) in mapOf("key" to "","mask" to "auto","polymorphic" to false,"adaptive_level" to 0,"dns" to ""))
                if(!document.contains(key)) document[key]=value
        fun write(obj: JsonObject, prefix: String = "") {
            for ((key, value) in obj) {
                if (key == "type") continue
                val path = if (prefix.isEmpty()) key else "$prefix.$key"
                if (value is JsonObject && !(type=="masterdns" && path=="options")) write(value, path)
                else {
                    fields[path] = value
                    DataStore.profileCacheStore.putString(cache(path), when(value) {
                        is JsonArray -> if(key == "resolvers") value.strings().joinToString("\n") else value.toCompact()
                        is JsonObject -> value.toCompact()
                        else -> value.toString()
                    })
                }
            }
        }
        write(document)
        if(type=="masterdns") {
            // The carrier upper-cases every key, so a key of any case is the same setting.
            val options=document.obj("options")
            for(key in MASTERDNS_FIELDS) {
                val value=options.keys().firstOrNull { it.uppercase()==key }?.let { options[it] }
                fields["mdns.$key"]=""
                DataStore.profileCacheStore.putString(cache("mdns.$key"),if(value is JsonObject || value is JsonArray) "" else value?.toString().orEmpty())
            }
            val rest=options.copy().also { o -> o.keys().filter { it.uppercase() in MASTERDNS_FIELDS }.forEach(o::remove) }
            DataStore.profileCacheStore.putString(cache("options"),rest.toCompact())
        }
        val order = when(type) {
            "openflux" -> listOf("name","secret") + openFluxKinds.map { "transport_$it" } + listOf("context")
            "dnstt" -> listOf("name","domain","pubkey","resolvers") + backendFields
            "vaydns" -> listOf("name","domain","pubkey","resolvers","record_type","dnstt_compat","clientid_size","idle_timeout","keepalive") + backendFields
            "slipstream" -> listOf("name","domain","cert","resolvers","authoritative","congestion_control","keep_alive_interval") + backendFields
            "masterdns","cottendns" -> listOf("name","domain","mkey","encryption","cotten.configPreset","resolvers") + MASTERDNS_FIELDS.map { "mdns.$it" } + "options"
            "soar" -> listOf("name","domain","pubkey","resolvers","soar.discovery","soar.country")
            "sstp" -> listOf("name","server","server_port","username","password","sni","allow_insecure","use_server_dns")
            "l2tp" -> listOf("name", "server", "server_port", "username", "password", "psk")
            "ikev2" -> listOf("name", "server", "server_port", "username", "password", "psk", "local_id", "remote_id", "ca")
            "openfluxkey" -> listOf("name","transport","doc_url","key_token","e2e_encryption")
            "aivpn" -> listOf("name","key","mask","polymorphic","adaptive_level","dns")
            "s3bypass" -> listOf("name") + listOf("endpoint","region","bucket","prefix","sessionsDir","accessKey","secretKey").map { "storage.$it" } +
                listOf("pollIntervalMs","writeIntervalMs","idleTimeoutSec","maxFileSizeBytes").map { "tuning.$it" }
            else -> listOf("name","provider","transport","room","key","token","channel","dns","device_id") + optionDefaults.keys.map { "options.$it" }
        }
        if(type=="openflux") for(kind in openFluxKinds) {
            val existing=document.array("transports").filterIsInstance<JsonObject>().firstOrNull { it.string("type")==kind }
            // Rarer carriers get a field only when the profile already uses them.
            if(existing==null && kind !in listOf("yandex","mailru","cupsonline")) continue
            val value=existing?.string(if(kind=="direct") "dial" else "url").orEmpty()
            fields["transport_$kind"]=value
            DataStore.profileCacheStore.putString(cache("transport_$kind"),value)
        }
        // write() skips every "type" member; the backend's is a field of its own.
        if(type in dnsTypes && !tkm.vitamin.vpn.outbound.types.DnsTunnel.keyed(type)) {
            val kind=document.obj("backend").string("type").ifEmpty { "socks" }
            fields["backend_type"]=kind
            DataStore.profileCacheStore.putString(cache("backend_type"),kind)
        }
        if(!fields.containsKey("name")) {
            fields["name"]=name
            DataStore.profileCacheStore.putString(cache("name"),name)
        }
        val ordered=order.mapNotNull { path -> fields[path]?.let { path to it } }
        fields.clear()
        fields.putAll(ordered)

    }

    override fun Outbound.serialize() {
        val result = document.copy()
        for ((path, original) in fields) {
            if(path.startsWith("transport_") || path.startsWith("mdns.") || path=="backend_type") continue
            val parts = path.split('.')
            var obj = result
            for (part in parts.dropLast(1)) obj = obj.obj(part)
            val key = parts.last()
            val text = DataStore.profileCacheStore.getString(cache(path)) ?: ""
            if(path.startsWith("options.") && text.isBlank()) { obj.remove(key); continue }
            obj[key] = when(original) {
                is Boolean -> text.toBooleanStrict()
                is Number -> text.toLong()
                is JsonArray -> if(key == "resolvers") JsonArray.of(*text.split(Regex("[,\\s]+" )).filter { it.isNotBlank() }.toTypedArray())
                    else JsonInput.parseValue(text) as? JsonArray ?: error("$key: JSON array required")
                is JsonObject -> if(text.isBlank()) JsonObject() else JsonInput.parseObjectOrNull(text) ?: error("$key: JSON object required")
                else -> text
            }
        }
        if(type=="masterdns") {
            val options=(result["options"] as? JsonObject) ?: JsonObject().also { result["options"]=it }
            for(key in MASTERDNS_FIELDS) {
                options.keys().filter { it.uppercase()==key }.forEach(options::remove)
                val text=DataStore.profileCacheStore.getString(cache("mdns.$key")).orEmpty().trim()
                if(text.isEmpty()) continue
                options[key]=when(text) { "true" -> true; "false" -> false; else -> text.toLongOrNull() ?: throw IllegalArgumentException("MasterDNS: в поле $key нужно число") }
            }
        }
        if(type=="olcrtc") {
            val transport=DataStore.profileCacheStore.getString(cache("transport")).orEmpty()
            val options=result.obj("options")
            for(key in optionDefaults.keys) if(!optionVisible(key,transport)) options.remove(key)
        }
        if(type=="openflux") {
            val transports=JsonArray()
            fun edited(kind:String)=DataStore.profileCacheStore.getString(cache("transport_$kind"))?.trim().orEmpty()
            val handled=mutableSetOf<String>()
            // The first carrier of a type is the one its field edits; any further ones pass through untouched.
            for(item in document.array("transports").filterIsInstance<JsonObject>()) {
                val kind=item.string("type")
                if(fields.containsKey("transport_$kind") && handled.add(kind)) {
                    val value=edited(kind)
                    if(value.isNotEmpty()) transports.add(item.copy().also { it[if(kind=="direct") "dial" else "url"]=value })
                } else transports.add(item.copy())
            }
            for(kind in openFluxKinds) {
                if(!fields.containsKey("transport_$kind") || kind in handled || edited(kind).isEmpty()) continue
                transports.add(jsonObjectOf("type" to kind,(if(kind=="direct") "dial" else "url") to edited(kind)))
            }
            result["transports"]=transports
            if(result.string("context").isBlank()) result.remove("context")
            if(result.string("secret").isEmpty()) result.remove("secret")
            // Several carriers only work as a Session.
            if(transports.size>1) result["negotiate"]=true
        }
        if(fields.containsKey("backend_type")) {
            val backend=result.obj("backend")
            backend["type"]=DataStore.profileCacheStore.getString(cache("backend_type")) ?: "socks"
            // Keep only what the chosen service uses, so a link shares no stale password or key.
            val used=when(backend.string("type")) { "ssh" -> listOf("user","password","pk"); "shadowsocks" -> listOf("password","method"); else -> listOf("user","password") }
            for(key in listOf("user","password","pk","method")) if(key !in used || backend.string(key).isEmpty()) backend.remove(key)
            result["backend"]=backend
        }
        if(type in dnsTypes) for(key in listOf("cert","idle_timeout","keepalive")) if(result.string(key).isBlank()) result.remove(key)
        val candidate = OutboundFactory.newByType(type)
        require(candidate.parseFromJson(result)) { "Проверьте параметры профиля" }
        (candidate as NativeCarrier).privateConfig(1080,1081,CarrierBridgeCredentials("validation","validation"))
        require(parseFromJson(result))
    }

    override suspend fun saveAndExit() {
        try { super.saveAndExit() }
        catch (e: IllegalArgumentException) {
            withContext(Dispatchers.Main) { Toast.makeText(this@NativeTransportSettingsActivity, e.message ?: "Проверьте параметры профиля", Toast.LENGTH_LONG).show() }
        }
    }

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        val labels = mutableMapOf("tag" to "Название", "name" to "Название", "server" to "Адрес сервера",
            "server_port" to "Порт сервера", "password" to "Пароль", "go_dns" to "DNS клиента",
            "device_id" to "Идентификатор устройства",
            "secret" to "Секрет", "context" to "Контекст", "codec" to "Кодек",
            "negotiate" to "Согласование транспорта", "transports" to "Транспорты (JSON)",
            "provider" to "Сервис", "transport" to "Транспорт", "room" to "Комната / ссылка",
            "key" to "Ключ (64 HEX)", "token" to "Токен сервиса", "channel" to "Канал комнаты", "dns" to "DNS",
            "vp8-fps" to "VP8: кадров/с", "vp8-batch" to "VP8: кадров в пакете", "fps" to "SEI: кадров/с", "batch" to "SEI: кадров в пакете",
            "frag" to "SEI: размер фрагмента", "ack-ms" to "SEI: ожидание ACK, мс", "video-w" to "Видео: ширина", "video-h" to "Видео: высота",
            "video-fps" to "Видео: кадров/с", "video-qr-size" to "QR: размер фрагмента (0 — авто)", "video-tile-module" to "Tile: размер модуля",
            "video-tile-rs" to "Tile: восстановление, %", "video-codec" to "Кодек видео", "video-qr-recovery" to "Восстановление QR",
            "domain" to "Домен туннеля", "pubkey" to "Публичный ключ сервера", "resolvers" to "DNS-резолверы",
            "record_type" to "Тип DNS-записи", "dnstt_compat" to "Совместимость с DNSTT", "clientid_size" to "Размер ClientID, байт",
            "idle_timeout" to "Тайм-аут простоя", "keepalive" to "Интервал keepalive", "cert" to "Сертификат сервера (PEM)",
            "authoritative" to "Резолвер — авторитетный сервер", "congestion_control" to "Управление перегрузкой",
            "keep_alive_interval" to "Keepalive QUIC, мс", "mkey" to "Ключ шифрования", "encryption" to "Шифрование", "configPreset" to "Пресет CottenDNS",
            "discovery" to "Искать рабочие резолверы страны", "country" to "Страна сети",
            "use_server_dns" to getString(R.string.sstp_use_server_dns),
            "backend_type" to "Сервис на сервере", "user" to "Логин", "username" to "Имя пользователя", "sni" to "SNI (Server Name)", "allow_insecure" to "Разрешить недоверенный сертификат", "pk" to "Приватный ключ SSH", "method" to "Метод шифрования",
            "endpoint" to "Адрес хранилища (endpoint)", "region" to "Регион", "bucket" to "Корзина (bucket)", "prefix" to "Префикс",
            "sessionsDir" to "Каталог сессий", "accessKey" to "Access Key", "secretKey" to "Secret Key",
            "pollIntervalMs" to "Опрос хранилища, мс", "writeIntervalMs" to "Запись в хранилище, мс",
            "idleTimeoutSec" to "Тайм-аут простоя, с", "maxFileSizeBytes" to "Наибольший объект, байт",
            "doc_url" to "Ссылка на документ или доску", "key_token" to "Ключ доступа", "e2e_encryption" to "Сквозное шифрование ключом",
            "options" to "Другие параметры MasterDNS (JSON)",
            "RESOLVER_BALANCING_STRATEGY" to "Выбор резолверов", "PACKET_DUPLICATION_COUNT" to "Дублирование пакетов (1–10)",
            "SETUP_PACKET_DUPLICATION_COUNT" to "Дублирование пакетов установки потока", "UPLOAD_COMPRESSION_TYPE" to "Сжатие отправки",
            "DOWNLOAD_COMPRESSION_TYPE" to "Сжатие приёма", "BASE_ENCODE_DATA" to "Base-кодирование данных",
            "MIN_UPLOAD_MTU" to "MTU отправки: минимум", "MAX_UPLOAD_MTU" to "MTU отправки: максимум",
            "MIN_DOWNLOAD_MTU" to "MTU приёма: минимум", "MAX_DOWNLOAD_MTU" to "MTU приёма: максимум",
            "mask" to "Маска трафика", "polymorphic" to "Полиморфная маска на основе выбранной", "adaptive_level" to "Уровень адаптации",
            "mtu" to "MTU")
        val choices = mutableMapOf(
            "provider" to listOf("jitsi","telemost","wbstream","vkcalls","vkteams","mtslink","dion","salutejazz","max","ktalk","bitrix24"),
            "transport" to listOf("datachannel","vp8channel","seichannel","videochannel"),
            "video-codec" to listOf("qrcode","tile"),
            "video-qr-recovery" to listOf("low","medium","high","highest"),
            "backend_type" to listOf("socks","ssh","shadowsocks"), "record_type" to tkm.vitamin.vpn.outbound.types.DnsTunnel.RECORD_TYPES,
            "congestion_control" to listOf("bbr","dcubic"), "encryption" to listOf("0","1","2","3","4","5"),
            "configPreset" to tkm.vitamin.vpn.outbound.types.DnsTunnel.COTTEN_PRESETS,
            "method" to listOf("chacha20-ietf-poly1305","aes-256-gcm","aes-128-gcm"))
        val captions=mutableMapOf("backend_type" to listOf("SOCKS5","SSH","Shadowsocks"),"record_type" to tkm.vitamin.vpn.outbound.types.DnsTunnel.RECORD_TYPES.map { it.uppercase() },
            "congestion_control" to listOf("BBR","DCUBIC"),"encryption" to listOf("Нет","XOR","ChaCha20","AES-128-GCM","AES-192-GCM","AES-256-GCM"),"configPreset" to listOf("Default","Speed","Survival","TCP Survival","Master/Storm"),
            "provider" to listOf("Jitsi","Телемост","WBStream","VK Calls","VK Teams","MTS Link","DION","SaluteJazz","MAX","Kontur Talk","Bitrix24"))
        if(editingOutbound.type=="masterdns") {
            choices["RESOLVER_BALANCING_STRATEGY"]=listOf("","1","2","3","4","5","6","7","8")
            captions["RESOLVER_BALANCING_STRATEGY"]=listOf("По умолчанию","Случайно","По кругу","Меньше потерь","Меньше задержка","Гибридная оценка",
                "Потери, затем задержка","Лучшие по потерям, случайно","Лучшие по потерям, по кругу")
            for(key in listOf("UPLOAD_COMPRESSION_TYPE","DOWNLOAD_COMPRESSION_TYPE")) {
                choices[key]=listOf("","0","1","2","3"); captions[key]=listOf("По умолчанию","Нет","ZSTD","LZ4","ZLIB")
            }
            choices["BASE_ENCODE_DATA"]=listOf("","true","false"); captions["BASE_ENCODE_DATA"]=listOf("По умолчанию","Включено","Выключено")
        }
        if(editingOutbound.type=="aivpn") {
            choices["mask"]=tkm.vitamin.vpn.outbound.types.Aivpn.MASKS
            captions["mask"]=listOf("Автоматически")+tkm.vitamin.vpn.outbound.types.Aivpn.MASKS.drop(1)
            choices["adaptive_level"]=listOf("0","1","2","3")
            labels["key"]="Ключ подключения (aivpn://…)"
            labels["dns"]="DNS внутри туннеля (до четырёх IPv4 через запятую; пусто — как в оригинале)"
        }
        if(editingOutbound.type=="openfluxkey") {
            choices["transport"]=tkm.vitamin.vpn.outbound.types.OpenFluxKey.TRANSPORTS
            captions["transport"]=listOf("Яндекс Документы","Яндекс Волга","Яндекс Доски","Mail.ru","МТС Линк","Телемост","Cups.online","Авито","Яндекс Документы, несколько")
        }
        val editors=linkedMapOf<String,Preference>()
        fun refreshEditors() {
            val backend=DataStore.profileCacheStore.getString(cache("backend_type")) ?: "socks"
            val backendUses=when(backend) { "ssh" -> listOf("user","password","pk"); "shadowsocks" -> listOf("password","method"); else -> listOf("user","password") }
            for(key in listOf("user","password","pk","method")) editors["backend.$key"]?.isVisible=key in backendUses
            val transport=DataStore.profileCacheStore.getString(cache("transport")).orEmpty()
            for((path,preference) in editors) if(path.startsWith("options.")) {
                val key=path.substringAfter('.')
                if(key in listOf("video-codec","video-qr-recovery")) { preference.isVisible=true;preference.isEnabled=transport=="videochannel" }
                else preference.isVisible=optionVisible(key,transport)
            }
        }
        for ((path, value) in fields) {
            val key = path.substringAfterLast('.')
            val preference: Preference = when {
                value is Boolean -> SwitchPreference(requireContext()).apply {
                    isPersistent = false
                    if(key == "use_server_dns") summary = getString(R.string.sstp_use_server_dns_summary)
                    // With a data store the framework re-reads a non-persistent switch on attach and finds only the default value.
                    isChecked = DataStore.profileCacheStore.getString(cache(path)).toBoolean()
                    setDefaultValue(isChecked)
                    setOnPreferenceChangeListener { _, next -> DataStore.profileCacheStore.putString(cache(path), next.toString()); true }
                }
                choices.containsKey(key) -> SimpleMenuPreference(requireContext()).apply {
                    entryValues = choices.getValue(key).toTypedArray()
                    entries = (captions[key] ?: choices.getValue(key)).toTypedArray()
                    this.value=DataStore.profileCacheStore.getString(cache(path))
                    summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                }
                else -> (if(path in listOf("go_dns","dns")) AnchoredTextPreference(requireContext())
                    else EditTextPreference(requireContext())).apply {
                    summaryProvider = if (key in listOf("password", "secret", "psk") || path.endsWith(".password")) {
                        androidx.preference.Preference.SummaryProvider<EditTextPreference> { pref ->
                            val text = pref.text
                            if (text.isNullOrEmpty()) "Не указано" else "••••••••"
                        }
                    } else {
                        EditTextPreference.SimpleSummaryProvider.getInstance()
                    }
                    positiveButtonText=getString(android.R.string.ok)
                    negativeButtonText=getString(android.R.string.cancel)
                    setOnBindEditTextListener {
                        it.inputType = when {
                            value is Number || path.startsWith("mdns.") -> InputType.TYPE_CLASS_NUMBER
                                key in listOf("password","secret","psk") -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                                key == "ca" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            key in listOf("cert","pk") || value is JsonArray || value is JsonObject -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        }
                    }
                    setOnPreferenceChangeListener { _, next ->
                        val text = next.toString()
                        when {
                            value is Number -> text.toLongOrNull() != null
                            value is JsonArray -> JsonInput.parseValue(text) is JsonArray
                            else -> true
                        }
                    }
                }
            }
            preference.key = cache(path)
            preference.title = when {
                path=="transport_direct" -> "Сервер (адрес:порт)"
                path=="transport_yandex" -> "Документ Яндекс"
                path=="transport_mailru" -> "Документ Mail.ru"
                path=="transport_cupsonline" -> "Документ Cups.online"
                path=="transport_vyandex" -> "Документ Яндекс (Volga)"
                path=="transport_boards" -> "Доска Яндекс"
                path=="transport_telemost" -> "Конференция Телемост"
                path=="transport_avito" -> "Комната Авито"
                else -> labels[key] ?: path.removePrefix("options.")
            }
            if(preference is EditTextPreference) preference.dialogTitle = preference.title
            if(path=="options" && value is JsonObject) {
                preference.summaryProvider=null
                preference.summary="Балансировка резолверов, MTU, дублирование и тайм-ауты. Пусто: настройки движка."
            }
            preference.setOnPreferenceChangeListener { _, next ->
                val text=next.toString()
                val range=optionLimits[path.removePrefix("options.")]
                if(value is Number && text.toLongOrNull()==null) return@setOnPreferenceChangeListener false
                if(path.startsWith("mdns.") && choices[key]==null && text.isNotBlank() && text.toLongOrNull()==null) return@setOnPreferenceChangeListener false
                if(value is JsonObject && text.isNotBlank() && JsonInput.parseObjectOrNull(text)==null) return@setOnPreferenceChangeListener false
                if(range!=null && text.toIntOrNull()?.let { it in range }!=true) return@setOnPreferenceChangeListener false
                if(key=="server_port" && text.toIntOrNull()?.let { it in 1..65535 }!=true) return@setOnPreferenceChangeListener false
                DataStore.profileCacheStore.putString(cache(path),text)
                if(path=="provider" && editingOutbound.type=="olcrtc") {
                    // The room service decides which channel can carry it: the editor follows the choice.
                    val current=DataStore.profileCacheStore.getString(cache("transport"))
                    val transport = when {
                        text in listOf("salutejazz","max","ktalk","bitrix24") -> "datachannel"
                        text in listOf("vkcalls","vkteams","mtslink","dion") || (text=="telemost" && current in listOf("datachannel","seichannel")) ||
                            (text=="wbstream" && current=="datachannel") -> "vp8channel"
                        else -> null
                    }
                    if (transport != null) {
                        DataStore.profileCacheStore.putString(cache("transport"), transport)
                        (editors["transport"] as? ListPreference)?.value = transport
                    }
                }
                refreshEditors()
                if(text!=next.toString()) { (preference as EditTextPreference).text=text;false } else true
            }
            if(path in listOf("go_dns","dns")) (preference as AnchoredTextPreference).onSelect = { anchor ->
                val values=(if(path=="go_dns") listOf("yandex","cloudflare","google","doh-yandex","doh-cloudflare","doh-google","operator")
                    else listOf("8.8.8.8:53","1.1.1.1:53","77.88.8.8:53")).toMutableList()
                val current=DataStore.profileCacheStore.getString(cache(path)).orEmpty()
                if(current.isNotEmpty() && current !in values) values.add(current)
                values.add("Ввести вручную")
                tkm.vitamin.vpn.ui.MobileSelector.showAt(anchor, values,
                    values.indexOf(DataStore.profileCacheStore.getString(cache(path)))) { index ->
                    if(index==values.lastIndex) onDisplayPreferenceDialog(preference)
                    else if(preference.callChangeListener(values[index])) preference.text=values[index]
                }
            }
            editors[path]=preference
            preferenceScreen.addPreference(preference)
        }
        if(editingOutbound.type in dnsTypes) preferenceScreen.addPreference(Preference(requireContext()).apply {
            summary=(if(editingOutbound.type=="slipstream" || tkm.vitamin.vpn.outbound.types.DnsTunnel.keyed(editingOutbound.type)) "Резолверы: по одному в строке, IP или IP:порт (UDP)."
                else "Резолверы: по одному в строке — IP или IP:порт (UDP), https://… (DoH), tls://… (DoT).")+
                " Без резолверов используются DNS-серверы текущей сети."+
                if(tkm.vitamin.vpn.outbound.types.DnsTunnel.keyed(editingOutbound.type)) "" else " Через туннель передаётся только TCP, DNS-запросы идут по TCP."
            isSelectable=false
        })
        if(editingOutbound.type=="s3bypass") preferenceScreen.addPreference(Preference(requireContext()).apply {
            summary="Доступ к корзине S3 и префикс выдаёт сервер S3 Bypass. Параметры опроса и записи совпадают с оригинальным клиентом."
            isSelectable=false
        })
        if(editingOutbound.type=="olcrtc") preferenceScreen.addPreference(Preference(requireContext()).apply {
            summary="Только TCP. DNS внутри туннеля использует TCP. Параметры транспорта должны совпадать с сервером."
            isSelectable=false
        })
    }

    private val dnsTypes=tkm.vitamin.vpn.outbound.types.DnsTunnel.TYPES
    private val backendFields=listOf("backend_type","backend.user","backend.password","backend.pk","backend.method")
    /** OpenFlux carriers in the order the original apps list them. */
    private val openFluxKinds=listOf("yandex","vyandex","boards","mailru","cupsonline","avito","telemost","direct")
    private val optionDefaults=linkedMapOf<String,Any>("vp8-fps" to 30,"vp8-batch" to 64,"fps" to 30,"batch" to 64,"frag" to 900,"ack-ms" to 2000,
        "video-w" to 1080,"video-h" to 1080,"video-fps" to 30,"video-qr-size" to 0,"video-tile-module" to 4,"video-tile-rs" to 0,"video-codec" to "qrcode","video-qr-recovery" to "low")
    private val optionLimits=mapOf("vp8-fps" to 1..120,"vp8-batch" to 1..64,"fps" to 1..120,"batch" to 1..64,"frag" to 1..65535,"ack-ms" to 1..60000,
        "video-w" to 1..4096,"video-h" to 1..4096,"video-fps" to 1..120,"video-qr-size" to 0..65535,"video-tile-module" to 1..270,"video-tile-rs" to 0..200)
    private fun optionVisible(key:String,transport:String)=when(transport) {
        "videochannel" -> key.startsWith("video-")
        "vp8channel" -> key.startsWith("vp8-")
        "seichannel" -> !key.contains('-') || key=="ack-ms"
        else -> false
    }
}
