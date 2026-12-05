package com.avidviewer.tv.data

/**
 * Dec 5, 2026 (owner): the provider gives out several addresses for the same lines; the reseller uses one of them
 * (Admin › Dashboard › Reseller lines). A playlist on one of the others connects to the one in use instead: the host
 * changes, the scheme, port, path and login stay. Set from each check-in (and kept, so it holds before the first one).
 */
object ServerAddresses {
    @Volatile private var to: String = ""
    @Volatile private var from: Set<String> = emptySet()

    fun set(to: String?, from: Collection<String>) {
        this.to = to?.trim()?.lowercase().orEmpty()
        this.from = from.map { it.trim().lowercase() }.filter { it.isNotBlank() && it != this.to }.toSet()
    }

    /** As JSON, to keep between starts. */
    fun save(): String = org.json.JSONObject().put("to", to).put("from", org.json.JSONArray(from.toList())).toString()
    fun load(s: String?) {
        val o = runCatching { org.json.JSONObject(s ?: return) }.getOrNull() ?: return
        val a = o.optJSONArray("from")
        set(o.optString("to"), (0 until (a?.length() ?: 0)).map { a!!.optString(it) })
    }

    /** [url] on the address in use when its host is one of the others; else unchanged. */
    fun move(url: String): String {
        if (to.isEmpty() || from.isEmpty() || url.isBlank()) return url
        val s = url.trim()
        val scheme = s.contains("://")
        val u = runCatching { java.net.URI(if (scheme) s else "http://$s") }.getOrNull() ?: return url
        val host = u.host?.lowercase() ?: return url
        if (host !in from) return url
        val i = s.indexOf(u.host!!, if (scheme) s.indexOf("://") + 3 else 0)
        return if (i < 0) url else s.substring(0, i) + to + s.substring(i + u.host!!.length)
    }
}
