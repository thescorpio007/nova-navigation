package com.nova.navigation

import android.content.Intent
import androidx.appcompat.app.AppCompatActivity

/** The yellow Layers button: only the map items, one switch each (same panel on the map and while driving). */
object MapItemsPanel {
    fun show(act: AppCompatActivity) {
        val cats = PoiMap.cats
        val names = T.arr(cats.map { it.emoji + "  " + it.title }.toTypedArray())
        val checked = BooleanArray(cats.size) { PoiMap.on(act, cats[it].key) }
        TBuilder(act).setTitle("Map items")
            .setMultiChoiceItems(names, checked) { _, i, on ->
                Prefs.setPoiOn(act, cats[i].key, on)
                PoiMap.selectionChanged()
            }
            .setNegativeButton("Close", null)
            .setPositiveButton("Settings 4 · Map items") { _, _ -> act.startActivity(Intent(act, SettingsActivity::class.java).putExtra("page", "mapitems")) }
            .show()
    }
}
