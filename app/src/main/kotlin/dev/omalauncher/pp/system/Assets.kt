package dev.omalauncher.pp.system

import android.content.Context

fun Context.assetText(name: String): String = assets.open(name).bufferedReader().use { it.readText() }
