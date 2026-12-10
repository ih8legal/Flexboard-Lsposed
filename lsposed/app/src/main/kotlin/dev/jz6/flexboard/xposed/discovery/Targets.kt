package dev.jz6.flexboard.xposed.discovery

import org.json.JSONObject
import java.io.File
import java.lang.reflect.Method

/** A method named the way DexKit names it, so it can be cached as text and resolved again later. */
data class MethodRef(
    val className: String,
    val methodName: String,
    val returnTypeName: String,
    val paramTypeNames: List<String>,
) {
    fun resolve(classLoader: ClassLoader): Method {
        val declaring = classLoader.loadClass(className)
        val params = paramTypeNames.map { resolveType(classLoader, it) }.toTypedArray()
        val returns = resolveType(classLoader, returnTypeName)
        return declaring.declaredMethods
            .single {
                it.name == methodName && it.returnType == returns &&
                    it.parameterTypes.contentEquals(params)
            }.apply { isAccessible = true }
    }

    fun toJson(): JSONObject =
        JSONObject()
            .put("c", className)
            .put("m", methodName)
            .put("r", returnTypeName)
            .put("p", org.json.JSONArray(paramTypeNames))

    companion object {
        fun fromJson(json: JSONObject): MethodRef {
            val params = json.getJSONArray("p")
            return MethodRef(
                json.getString("c"),
                json.getString("m"),
                json.getString("r"),
                List(params.length()) { params.getString(it) },
            )
        }
    }
}

internal fun resolveType(classLoader: ClassLoader, name: String): Class<*> =
    when (name) {
        "boolean" -> Boolean::class.javaPrimitiveType!!
        "byte" -> Byte::class.javaPrimitiveType!!
        "char" -> Char::class.javaPrimitiveType!!
        "double" -> Double::class.javaPrimitiveType!!
        "float" -> Float::class.javaPrimitiveType!!
        "int" -> Int::class.javaPrimitiveType!!
        "long" -> Long::class.javaPrimitiveType!!
        "short" -> Short::class.javaPrimitiveType!!
        "void" -> Void.TYPE
        else -> classLoader.loadClass(name)
    }

/**
 * Everything the hooks need that Gboard's obfuscation renames between releases.
 *
 * Each field is found by what the code *does* — a string it mentions, who calls it, what shape it
 * has — never by its letter. A target that cannot be found stays null and only its own feature is
 * skipped; the rest still installs.
 */
data class Targets(
    /** `(String, long)` phenotype flag factory. Declares `vibration_effect_min_sdk` and friends. */
    val longFlagFactory: MethodRef?,
    /** `(String, boolean)` sibling of [longFlagFactory] on the same class. */
    val boolFlagFactory: MethodRef?,
    /** `(Context) -> int` vibration mode selector the key-release effect asks. */
    val vibrationMode: MethodRef?,
    /** `ScrubMotionEventHandler.g(MotionEvent)`, the engine's entry point. */
    val scrubHandle: MethodRef?,
    /** The scrub state's `a(int) -> CharSequence`: performs the delete and returns what it removed. */
    val takeDeletedText: MethodRef?,
    /** Why anything is null, for the settings screen. Empty when everything resolved. */
    val failures: List<String>,
    /** The suggestion strip's `(List, Candidate, boolean)` setter. Optional: swipe up only. */
    val candidateStrip: MethodRef? = null,
    /** `LatinIme`'s `(Candidate, boolean)` pick, the same call a tap on a suggestion makes. */
    val selectCandidate: MethodRef? = null,
) {
    val complete: Boolean get() = failures.isEmpty()

    fun toJson(): JSONObject {
        fun JSONObject.putRef(key: String, ref: MethodRef?): JSONObject =
            if (ref == null) this else put(key, ref.toJson())
        return JSONObject()
            .putRef("longFlagFactory", longFlagFactory)
            .putRef("boolFlagFactory", boolFlagFactory)
            .putRef("vibrationMode", vibrationMode)
            .putRef("scrubHandle", scrubHandle)
            .putRef("takeDeletedText", takeDeletedText)
            .putRef("candidateStrip", candidateStrip)
            .putRef("selectCandidate", selectCandidate)
            .put("failures", org.json.JSONArray(failures))
    }

    companion object {
        fun fromJson(json: JSONObject): Targets {
            fun ref(key: String) = json.optJSONObject(key)?.let(MethodRef::fromJson)
            val failures = json.optJSONArray("failures")
            return Targets(
                ref("longFlagFactory"),
                ref("boolFlagFactory"),
                ref("vibrationMode"),
                ref("scrubHandle"),
                ref("takeDeletedText"),
                List(failures?.length() ?: 0) { failures!!.getString(it) },
                ref("candidateStrip"),
                ref("selectCandidate"),
            )
        }
    }
}

/**
 * Resolved targets, remembered per Gboard build.
 *
 * Keyed by Gboard's version code **and** its last-update time, so an update (or a reinstall of the
 * same version) re-runs the DexKit search once and every later start is a file read. Only complete
 * results are stored; a partial one is searched again next start, because the cause may have been
 * transient (DexKit failing to load) rather than a real absence.
 */
object TargetCache {
    data class Key(
        val gboardVersionCode: Long,
        val gboardLastUpdate: Long,
        val moduleVersionCode: Long,
    )

    fun load(dataDir: String, key: Key): Targets? {
        val file = file(dataDir)
        if (!file.isFile) return null
        return try {
            val root = JSONObject(file.readText())
            val stored = root.getJSONObject("key")
            val matches =
                stored.getLong("g") == key.gboardVersionCode &&
                    stored.getLong("t") == key.gboardLastUpdate &&
                    stored.getLong("m") == key.moduleVersionCode
            if (matches) Targets.fromJson(root.getJSONObject("targets")) else null
        } catch (_: Exception) {
            null
        }
    }

    fun store(dataDir: String, key: Key, targets: Targets) {
        if (!targets.complete) return
        try {
            val file = file(dataDir)
            file.parentFile?.mkdirs()
            val root =
                JSONObject()
                    .put(
                        "key",
                        JSONObject()
                            .put("g", key.gboardVersionCode)
                            .put("t", key.gboardLastUpdate)
                            .put("m", key.moduleVersionCode),
                    ).put("targets", targets.toJson())
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.writeText(root.toString())
            if (!temporary.renameTo(file)) temporary.delete()
        } catch (_: Exception) {
            // A cache that cannot be written only costs a re-search next start.
        }
    }

    private fun file(dataDir: String) = File(dataDir, "files/flexboard/targets.json")
}
