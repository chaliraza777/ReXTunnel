package com.rex.tunnel

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class Profile(val id: String, var group: String, var link: String, var ping: Int = -1) {
    val node: Node? get() = Node.parse(link)
}

class Group(val id: String, var name: String, var url: String, var pin: String = "")

/** Configs, subscription groups and settings, kept in app-private storage. */
object Store {
    private fun p(c: Context) = c.getSharedPreferences("rt", Context.MODE_PRIVATE)

    fun profiles(c: Context): MutableList<Profile> {
        val a = try { JSONArray(p(c).getString("profiles", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Profile(it.optString("id"), it.optString("g", "default"), it.optString("link"), it.optInt("ping", -1)) }.toMutableList()
    }

    fun saveProfiles(c: Context, l: List<Profile>) {
        val a = JSONArray()
        for (x in l) a.put(JSONObject().put("id", x.id).put("g", x.group).put("link", x.link).put("ping", x.ping))
        p(c).edit().putString("profiles", a.toString()).apply()
    }

    fun add(c: Context, group: String, nodes: List<Node>): Int {
        val l = profiles(c)
        for (n in nodes) l.add(Profile(UUID.randomUUID().toString(), group, n.toLink()))
        saveProfiles(c, l)
        if (selected(c) == null && l.isNotEmpty()) select(c, l.first().id)
        return nodes.size
    }

    fun groups(c: Context): MutableList<Group> {
        val a = try { JSONArray(p(c).getString("groups", "[]")) } catch (e: Exception) { JSONArray() }
        val l = mutableListOf(Group("default", "Default", ""))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.forEach { l.add(Group(it.optString("id"), it.optString("name"), it.optString("url"), it.optString("pin"))) }
        return l
    }

    fun saveGroups(c: Context, l: List<Group>) {
        val a = JSONArray()
        for (g in l) if (g.id != "default") a.put(JSONObject().put("id", g.id).put("name", g.name).put("url", g.url).put("pin", g.pin))
        p(c).edit().putString("groups", a.toString()).apply()
    }

    fun selected(c: Context): Profile? { val id = p(c).getString("sel", "") ?: ""; return profiles(c).firstOrNull { it.id == id } }
    fun select(c: Context, id: String) = p(c).edit().putString("sel", id).apply()
    var tab: String = "default"

    fun str(c: Context, k: String, d: String) = p(c).getString(k, d) ?: d
    fun setStr(c: Context, k: String, v: String) = p(c).edit().putString(k, v).apply()
    fun flag(c: Context, k: String, d: Boolean) = p(c).getBoolean(k, d)
    fun setFlag(c: Context, k: String, v: Boolean) = p(c).edit().putBoolean(k, v).apply()
}
