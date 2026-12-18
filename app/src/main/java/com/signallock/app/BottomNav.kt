package com.signallock.app

import android.content.Intent
import android.content.res.ColorStateList
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** 底部导航栏：四个页面共用，切换时复用已有页面。 */
object BottomNav {
    fun bind(activity: AppCompatActivity, current: String) {
        val tabs = listOf(
            Triple("home", R.id.navHome, MainActivity::class.java),
            Triple("band", R.id.navBand, BandLockActivity::class.java),
            Triple("cell", R.id.navCell, CellLockActivity::class.java),
            Triple("log", R.id.navLog, LogActivity::class.java),
        )
        for ((key, id, target) in tabs) {
            val tv = activity.findViewById<TextView>(id) ?: continue
            val active = key == current
            if (active) {
                tv.setBackgroundResource(R.drawable.bg_nav_active)
                tv.setTextColor(ContextCompat.getColor(activity, R.color.primary))
                tv.setCompoundDrawableTintList(ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.primary)))
            } else {
                tv.background = null
                tv.setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
                tv.setCompoundDrawableTintList(ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.text_secondary)))
            }
            tv.setOnClickListener {
                if (key == current) return@setOnClickListener
                val intent = Intent(activity, target).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                activity.startActivity(intent)
                activity.overridePendingTransition(0, 0)
            }
        }
    }
}
