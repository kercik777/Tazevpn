package tkm.vitamin.vpn.group

import android.util.AtomicFile
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.outbound.json.JsonInput
import tkm.vitamin.vpn.outbound.json.JsonObject
import java.io.File
import java.io.FileNotFoundException

/** Cache exit-country results by group and profile content so unchanged servers are not retested after each update. */
internal object SubscriptionCountryVerdicts {
    private const val DIR = "subscription_country_verdicts"

    private fun file(groupId: Long) = AtomicFile(File(File(app.noBackupFilesDir, DIR), "$groupId.json"))

    fun load(groupId: Long): HashMap<String, String> {
        val result = HashMap<String, String>()
        val json = try {
            JsonInput.parseObjectOrNull(String(file(groupId).readFully(), Charsets.UTF_8))
        } catch (_: FileNotFoundException) {
            null
        } catch (e: Exception) {
            Logs.w(e)
            null
        } ?: return result
        for ((key, _) in json) {
            val country = json.string(key)
            if (key.isNotEmpty() && country.isNotEmpty()) result[key] = country
        }
        return result
    }

    fun save(groupId: Long, values: Map<String, String>) {
        val atomic = file(groupId)
        if (values.isEmpty()) {
            atomic.delete()
            return
        }
        val json = JsonObject()
        values.forEach { (key, country) -> json[key] = country }
        atomic.baseFile.parentFile?.mkdirs()
        val stream = try {
            atomic.startWrite()
        } catch (e: Exception) {
            Logs.w(e)
            return
        }
        try {
            stream.write(json.toCompact().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            Logs.w(e)
        }
    }

    fun clear(groupId: Long) = file(groupId).delete()
}
