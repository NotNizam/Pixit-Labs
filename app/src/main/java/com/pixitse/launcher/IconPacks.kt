package com.pixitse.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.drawable.Drawable
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** Reads standard (ADW / Nova style) icon packs installed on the phone. */
class IconPack private constructor(
    private val res: Resources,
    private val pkg: String,
    private val map: Map<String, String>
) {
    fun icon(appPkg: String, activity: String): Drawable? = runCatching {
        val name = map["$appPkg/$activity"] ?: return null
        val id = res.getIdentifier(name, "drawable", pkg)
        if (id == 0) null else res.getDrawable(id, null)
    }.getOrNull()

    companion object {
        /** Installed packs as (package, name). */
        fun installed(context: Context): List<Pair<String, String>> {
            val pm = context.packageManager
            return listOf("org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme")
                .flatMap { pm.queryIntentActivities(Intent(it), 0) }
                .map { it.activityInfo.packageName to it.activityInfo.applicationInfo.loadLabel(pm).toString() }
                .distinctBy { it.first }
                .sortedBy { it.second.lowercase() }
        }

        fun load(pm: PackageManager, pkg: String): IconPack? = runCatching {
            val res = pm.getResourcesForApplication(pkg)
            val id = res.getIdentifier("appfilter", "xml", pkg)
            val stream = if (id == 0) res.assets.open("appfilter.xml") else null
            val xml: XmlPullParser = if (stream == null) res.getXml(id)
                else XmlPullParserFactory.newInstance().newPullParser().apply { setInput(stream, "utf-8") }
            val map = HashMap<String, String>()
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG || xml.name != "item") continue
                val component = xml.getAttributeValue(null, "component") ?: continue
                val drawable = xml.getAttributeValue(null, "drawable") ?: continue
                if (!component.startsWith("ComponentInfo{")) continue
                val parts = component.removePrefix("ComponentInfo{").removeSuffix("}").split("/")
                if (parts.size != 2) continue
                val cls = if (parts[1].startsWith(".")) parts[0] + parts[1] else parts[1]
                map["${parts[0]}/$cls"] = drawable
            }
            stream?.close()
            IconPack(res, pkg, map)
        }.getOrNull()
    }
}
