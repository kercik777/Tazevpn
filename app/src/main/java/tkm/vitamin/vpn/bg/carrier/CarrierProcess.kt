package tkm.vitamin.vpn.bg.carrier

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import tkm.vitamin.vpn.utils.kill
import tkm.vitamin.vpn.utils.waitEnd

enum class CarrierKind(val executable: String, val configFlag: String, val minimumApi: Int) {
    OPENFLUX("libopenflux.so", "--rawline-config", 24),
    OPENFLUXKEY("libopenfluxkey.so", "--rawline-config", 24),
    OLCRTC("libolcrtc.so", "--rawline-config", 24),
    DNSTT("libdnstun.so", "--rawline-config", 24),
    VAYDNS("libdnstun.so", "--rawline-config", 24),
    SLIPSTREAM("libdnstun.so", "--rawline-config", 24),
    MASTERDNS("libmasterdns.so", "--rawline-config", 24),
    COTTENDNS("libcottendns.so", "--rawline-config", 24),
    SOAR("libsoar.so", "--rawline-config", 24),
    S3BYPASS("libs3bypass.so", "--rawline-config", 24),
    AIVPN("libaivpn.so", "--rawline-config", 24),
    SSTP("libsstp.so", "--rawline-config", 24);

    // SOCKS payload capability: these clients carry TCP only.
    val tcpOnly: Boolean get() = this in listOf(OLCRTC, DNSTT, VAYDNS, SLIPSTREAM, MASTERDNS, COTTENDNS, SOAR)
}

/** Per-launch credentials, deliberately without a generated toString() containing secrets. */
class CarrierBridgeCredentials(val username: String, val password: String) {
    init {
        require(username.toByteArray(Charsets.UTF_8).size in 1..255)
        require(password.toByteArray(Charsets.UTF_8).size in 1..255)
    }
    companion object {
        fun fresh() = CarrierBridgeCredentials(UUID.randomUUID().toString(), UUID.randomUUID().toString())
    }
}

/** Native client owner. Config secrets are removed before provider output enters application logs. */
class CarrierProcess private constructor(private val process: Process, private val config: File, allowInteractions: Boolean, private val kind: CarrierKind,
    private val onStatus: (NativeConnectionStage) -> Unit) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val startupFailure = java.util.concurrent.atomic.AtomicReference<String?>(null)
    private val captcha=CarrierCaptchaBridge(process,allowUi=allowInteractions,client=if(kind==CarrierKind.OPENFLUXKEY) "openfluxkey" else "openflux")
    private val health=NativeTransportHealth()
    fun recoveryFailure(): Pair<String,Boolean>? {
        if(closed.get() || captcha.waiting) return null
        if(captcha.userCancelled) return "Проверка Яндекса отменена" to true
        startupFailure.get()?.let { return it to true }
        val exited=try { process.exitValue();true } catch(_:IllegalThreadStateException) { false }
        if(health.wrongPassword(false)) return WRONG_PASSWORD to true
        return if(exited || health.needsRestart(false,false)) "Транспорт потерял соединение" to false else null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        captcha.close()
        runCatching { process.outputStream.write("STOP\n".toByteArray()); process.outputStream.flush() }
        runCatching { process.outputStream.close() }
        // Let the Go wrapper shut down its Rust child before sending SIGTERM.
        val deadline=System.nanoTime()+NativeSessionPolicy.shutdownGraceMs(kind)*1_000_000L
        var exited=false
        while(System.nanoTime()<deadline) {
            exited=try { process.exitValue();true } catch(_:IllegalThreadStateException) { false }
            if(exited) break
            try { Thread.sleep(20) } catch(_:InterruptedException) { Thread.currentThread().interrupt();break }
        }
        if(!exited) {
            // waitFor(timeout) and destroyForcibly only exist from Android 8, our minSdk is 24.
            runCatching { process.destroy() }
            val terminated=process.waitEnd(1_000)
            if(!terminated) {
                runCatching { process.kill() }
                process.waitEnd(1_000)
            }
        }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        config.parentFile?.deleteRecursively()
    }

    companion object {
        private const val WRONG_PASSWORD="Неверный пароль подключения или несовместимый WRAP: сервер не отвечает на рукопожатие"

        suspend fun start(
            kind: CarrierKind, nativeDirectory: File, privateDirectory: File,
            apiLevel: Int, privateJson: String, socksPort: Int,
            bridgeCredentials: CarrierBridgeCredentials,
            timeoutMs: Long = 60_000,
            allowInteractions: Boolean = true,
            onStatus: (NativeConnectionStage) -> Unit = {},
            onCreated: ((CarrierProcess) -> Unit)? = null,
            launch: (ProcessBuilder) -> Process = { it.start() },
        ): CarrierProcess {
            coroutineContext.ensureActive()
            val remaining=NativeSessionPolicy.startupTimeoutMs(kind,timeoutMs)
            check(remaining>0) { "Transport client startup timed out" }
            return startOnce(kind,nativeDirectory,privateDirectory,apiLevel,
                privateJson,socksPort,bridgeCredentials,
                remaining,allowInteractions,onStatus,onCreated,launch)
        }

        private suspend fun startOnce(
            kind: CarrierKind, nativeDirectory: File, privateDirectory: File,
            apiLevel: Int, privateJson: String, socksPort: Int,
            bridgeCredentials: CarrierBridgeCredentials,
            timeoutMs: Long = 60_000,
            allowInteractions: Boolean = true,
            onStatus: (NativeConnectionStage) -> Unit,
            onCreated: ((CarrierProcess) -> Unit)?,
            launch: (ProcessBuilder) -> Process = { it.start() },
        ): CarrierProcess {
            // withContext may discard a successful return when cancellation wins the
            // dispatcher hand-off. Keep ownership outside it so that process is closed too.
            var owner: CarrierProcess? = null
            try {
                return withContext(Dispatchers.IO) {
                    require(apiLevel >= kind.minimumApi) { "Transport requires Android API ${kind.minimumApi}" }
                    require(socksPort in 1..65535 && timeoutMs > 0)
                    require(privateJson.toByteArray(Charsets.UTF_8).size <= 65_536) { "Transport configuration is too large" }
                    val executable = File(nativeDirectory, kind.executable)
                    check(executable.isFile && executable.canExecute()) { "Transport client is not installed" }
                    if (kind == CarrierKind.SLIPSTREAM) {
                        check(File(nativeDirectory, "libslipstream.so").canExecute()) { "Slipstream transport client is not installed" }
                    }
                    check(privateDirectory.isDirectory || privateDirectory.mkdirs()) { "Private transport directory unavailable" }
                    val sessionDirectory=File(privateDirectory,"session-"+UUID.randomUUID().toString())
                    check(sessionDirectory.mkdir()) { "Cannot create private transport session" }
                    val config=File(sessionDirectory,"config.json")
                    check(config.createNewFile()) { "Cannot create private transport configuration" }
                    try {
                        check(config.setReadable(false, false) && config.setWritable(false, false)
                            && config.setReadable(true, true) && config.setWritable(true, true)) { "Cannot protect transport configuration" }
                        config.writeText(privateJson, Charsets.UTF_8)
                        val builder = ProcessBuilder(executable.absolutePath, kind.configFlag, config.absolutePath)
                            .directory(nativeDirectory).redirectErrorStream(true)
                        builder.environment()["XDG_CACHE_HOME"] = privateDirectory.absolutePath
                        // aivpn-client keeps its server descriptors under HOME and its control token under XDG_RUNTIME_DIR.
                        if (kind == CarrierKind.AIVPN) {
                            val state = File(privateDirectory, "aivpn")
                            check(state.isDirectory || state.mkdirs()) { "Cannot create private AIVPN state" }
                            builder.environment()["HOME"] = state.absolutePath
                            builder.environment()["XDG_RUNTIME_DIR"] = sessionDirectory.absolutePath
                        }
                        val child = try { launch(builder) } catch (_: Exception) {
                            throw IllegalStateException("Cannot start transport client")
                        }
                        val running = CarrierProcess(child, config,allowInteractions,kind,onStatus)
                        owner = running
                        onCreated?.invoke(running)
                        runCatching { onStatus(NativeConnectionStage.CONNECTING) }
                        val redactor = CarrierLogRedactor(privateJson, bridgeCredentials)
                        moe.matsuri.nb4a.utils.CoreLog.write("[Info] [${kind.name}] Starting native transport")
                        val outputReader=Thread({ runCatching { child.inputStream.bufferedReader().use { input ->
                            input.forEachLine { line ->
                                runCatching { onStatus(running.health.accept(line)) }
                                running.captcha.accept(line)
                                NativeSessionPolicy.startupFailure(line)?.let(redactor::redact)?.let {
                                    running.startupFailure.compareAndSet(null, it)
                                }
                                redactor.redact(line)?.let { safe -> moe.matsuri.nb4a.utils.CoreLog.write("[Info] [${kind.name}] $safe") }
                            }
                        } }.also { running.captcha.close() } }, "Rawline-carrier-output").apply { isDaemon = true; start() }
                        var deadline = System.nanoTime() + timeoutMs * 1_000_000
                        var lastWaitTick=System.nanoTime()
                        var interactionBudget=20L*60*1_000_000_000L
                        while (System.nanoTime() < deadline) {
                            coroutineContext.ensureActive()
                            check(!running.captcha.interactionRequired) { "Confirmation required; connect this profile before testing" }
                            check(!running.captcha.userCancelled) { "Confirmation cancelled" }
                            running.startupFailure.get()?.let { throw IllegalStateException(it) }
                            if(running.health.wrongPassword(running.captcha.waiting)) throw IllegalStateException(WRONG_PASSWORD)
                            val now=System.nanoTime()
                            if(running.captcha.waiting) {
                                val paused=(now-lastWaitTick).coerceAtMost(interactionBudget)
                                deadline+=paused;interactionBudget-=paused
                            }
                            lastWaitTick=now
                            val exitCode = try { child.exitValue() } catch (_: IllegalThreadStateException) { null }
                            if (exitCode != null) {
                                outputReader.join(200)
                                running.startupFailure.get()?.let { throw IllegalStateException(it) }
                                error(running.startupFailure.get() ?: "${kind.name} stopped before becoming ready (exit code $exitCode)")
                            }
                            if (socksReady(socksPort, bridgeCredentials)) {
                                moe.matsuri.nb4a.utils.CoreLog.write("[Info] [${kind.name}] Native transport ready")
                                runCatching { onStatus(NativeConnectionStage.CONNECTED) }
                                return@withContext running
                            }
                            running.startupFailure.get()?.let { throw IllegalStateException(it) }
                            delay(100)
                        }
                        throw IllegalStateException("Transport client startup timed out")
                    } catch (error: Throwable) {
                        // The pool closes a cancelled startup off the service thread, keeping its session reserved.
                        if (error is kotlinx.coroutines.CancellationException && onCreated != null && owner != null) {
                            owner = null
                            throw error
                        }
                        owner?.close()
                        config.parentFile?.deleteRecursively()
                        throw error
                    }
                }
            } catch (error: Throwable) {
                if (error is kotlinx.coroutines.CancellationException && onCreated != null && owner != null) {
                    owner = null
                    throw error
                }
                owner?.close()
                throw error
            }
        }

        internal fun socksReady(port: Int, credentials: CarrierBridgeCredentials): Boolean = runCatching {
            // A loopback address alone does not isolate this listener from other Android apps.
            // Reject a client which accepts the no-authentication method, even if auth also works.
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 200)
                socket.soTimeout = 200
                socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                val input = socket.getInputStream()
                if (input.read() != 5 || input.read() != 255) return@runCatching false
            }
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 200)
                socket.soTimeout = 200
                val output = socket.getOutputStream()
                output.write(byteArrayOf(5, 1, 2))
                val input = socket.getInputStream()
                if (input.read() != 5 || input.read() != 2) return@runCatching false
                val username = credentials.username.toByteArray(Charsets.UTF_8)
                val password = credentials.password.toByteArray(Charsets.UTF_8)
                output.write(byteArrayOf(1, username.size.toByte()) + username +
                    byteArrayOf(password.size.toByte()) + password)
                input.read() == 1 && input.read() == 0
            }
        }.getOrDefault(false)
    }
}
