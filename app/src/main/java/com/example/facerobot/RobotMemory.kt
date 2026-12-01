package com.example.facerobot

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pangmatagalang alaala ni Rustech tungkol sa mga kausap niya (sa phone lang naka-save, SharedPreferences).
 *
 * - Si Gemini ang nagsasabi kung ano ang dapat tandaan (field na "remember" sa sagot niya) - maiikling
 *   katotohanan lang (hal. "paborito niya ang adobo", "may anak siyang si Mia").
 * - Per-tao ang alaala (ayon sa pangalan ng nakilalang mukha). Kapag walang kilalang mukha, "bisita" ang gamit.
 * - Limitado ang laki para hindi bumigat ang prompt: MAX_PER_PERSON na fact bawat tao, MAX_PEOPLE na tao.
 * - HINDI ito kasama sa Export/Import settings (tingnan ang SettingsBackupCore.NEVER_KEYS) - personal ito sa phone.
 */
class RobotMemory(private val prefs: SharedPreferences) {

    companion object {
        const val KEY = "robot_memory_json"
        const val GUEST = "bisita"
        private const val MAX_PER_PERSON = 25
        private const val MAX_PEOPLE = 12
        private const val MAX_FACT_CHARS = 140
    }

    private fun personKey(name: String?): String =
        name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: GUEST

    @Synchronized
    private fun load(): LinkedHashMap<String, MutableList<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        val raw = prefs.getString(KEY, null) ?: return out
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val arr = root.optJSONArray(k) ?: continue
                val list = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "").trim()
                    if (s.isNotEmpty()) list.add(s)
                }
                if (list.isNotEmpty()) out[k] = list
            }
        } catch (_: Exception) {
            // sirang data - magsimula ulit nang malinis
        }
        return out
    }

    @Synchronized
    private fun save(map: Map<String, List<String>>) {
        val root = JSONObject()
        for ((k, v) in map) {
            if (v.isEmpty()) continue
            val arr = JSONArray()
            v.forEach { arr.put(it) }
            root.put(k, arr)
        }
        prefs.edit().putString(KEY, root.toString()).apply()
    }

    /** Mga alam ni Rustech tungkol sa taong ito (pinakabago ang nasa dulo). Kasama ang alaala tungkol sa "bisita". */
    fun factsFor(name: String?): List<String> {
        val map = load()
        return map[personKey(name)].orEmpty()
    }

    /** Idagdag ang isang fact. Ibinabalik kung talagang nadagdag (hindi duplicate). */
    @Synchronized
    fun add(name: String?, rawFact: String): Boolean {
        val fact = rawFact.trim().replace(Regex("\\s+"), " ").take(MAX_FACT_CHARS)
        if (fact.length < 6) return false
        val map = load()
        val key = personKey(name)
        val list = map.getOrPut(key) { ArrayList() }
        val norm = fact.lowercase()
        // Duplicate o halos pareho? (isa ay nakapaloob sa isa) - palitan na lang ng mas bago/mas buo
        val dupIdx = list.indexOfFirst {
            val o = it.lowercase()
            o == norm || o.contains(norm) || norm.contains(o)
        }
        if (dupIdx >= 0) {
            if (list[dupIdx].length >= fact.length) return false
            list.removeAt(dupIdx)
        }
        list.add(fact)
        while (list.size > MAX_PER_PERSON) list.removeAt(0)
        // Limitahan ang bilang ng tao: tanggalin ang pinakaluma (una sa map)
        while (map.size > MAX_PEOPLE) {
            val first = map.keys.first()
            if (first == key) break
            map.remove(first)
        }
        save(map)
        return true
    }

    fun clearPerson(name: String?) {
        val map = load()
        if (map.remove(personKey(name)) != null) save(map)
    }

    fun clearAll() {
        prefs.edit().remove(KEY).apply()
    }

    /** Kabuuang bilang ng lahat ng naka-save na fact. */
    fun count(): Int = load().values.sumOf { it.size }

    /** Bilang ng tao na may alaala. */
    fun peopleCount(): Int = load().size
}
