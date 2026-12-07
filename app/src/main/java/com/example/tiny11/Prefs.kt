package com.example.tiny11

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    const val RELEASE = "release_id"
    const val INSTALL_STARTED = "install_started"
    const val INSTALLED = "installed"
    const val ISO_PATH = "iso_path_"   // + release id

    fun get(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("tiny11", Context.MODE_PRIVATE)
}
