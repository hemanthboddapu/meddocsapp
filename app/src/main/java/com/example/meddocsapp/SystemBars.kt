package com.example.meddocsapp

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.bottomnavigation.BottomNavigationView

/**
 * Edge-to-edge for every screen (required from Android 15 when targeting SDK 35+).
 *
 * - The coloured top app bar extends behind the status bar (white status icons).
 * - The screen content is padded above the navigation bar and the keyboard.
 *
 * Registered once in [MedDocsApplication]; individual activities need no code.
 */
object SystemBars {

    /** Screens that manage their own full-screen layout. */
    private val excluded = setOf(ImageViewActivity::class.java.name)

    fun register(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            // onStart runs after setContentView on every API level (onActivityPostCreated is API 29+).
            override fun onActivityStarted(activity: Activity) = apply(activity)
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun apply(activity: Activity) {
        if (activity !is ComponentActivity || activity.javaClass.name in excluded) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val root = content.getChildAt(0) ?: return
        if (root.getTag(R.id.tag_system_bars_applied) == true) return
        root.setTag(R.id.tag_system_bars_applied, true)
        val topBar: View? = root.findFirst { it is AppBarLayout } ?: root.findFirst { it is Toolbar }
        val hasBottomNav = root.findFirst { it is BottomNavigationView } != null

        // White status icons over the coloured app bar; otherwise follow light/dark theme.
        activity.enableEdgeToEdge(
            statusBarStyle = if (topBar != null) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        topBar?.let { bar ->
            val initialTop = bar.paddingTop
            ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                v.updatePadding(top = initialTop + bars.top)
                insets
            }
        }

        val initialBottom = root.paddingBottom
        val initialTop = root.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = when {
                ime.bottom > 0 -> ime.bottom
                hasBottomNav -> 0 // BottomNavigationView pads itself
                else -> bars.bottom
            }
            v.updatePadding(
                top = if (topBar == null) initialTop + bars.top else initialTop,
                bottom = initialBottom + bottom
            )
            // Let children (app bar, bottom nav) see the insets too.
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun View.findFirst(predicate: (View) -> Boolean): View? {
        if (predicate(this)) return this
        if (this is ViewGroup) {
            for (i in 0 until childCount) {
                getChildAt(i).findFirst(predicate)?.let { return it }
            }
        }
        return null
    }
}
