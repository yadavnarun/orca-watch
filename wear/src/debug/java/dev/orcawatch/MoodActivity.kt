package dev.orcawatch

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import dev.orcawatch.critter.Critter
import dev.orcawatch.critter.Look
import dev.orcawatch.critter.Outfit
import dev.orcawatch.critter.Spot
import dev.orcawatch.critter.Stage
import dev.orcawatch.critter.Mood

/** For looking at the character on a watch without waiting for a bot to do something. */
class MoodActivity : Activity() {
    private lateinit var stage: Stage

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        stage = Stage(this)
        setContentView(stage)
        onNewIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        stage.onResume()
    }

    override fun onStop() {
        stage.onPause()
        super.onStop()
    }

    /** Extras: `moods` and `outfits`, comma-separated and shown four to a screen, and `fur`, a colour. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val moods = (intent.getStringExtra("moods") ?: "IDLE").split(',').map(Mood::valueOf)
        val outfits = (intent.getStringExtra("outfits") ?: "NONE").split(',').map(Outfit::valueOf)
        val furs = listOf(Color.parseColor(intent.getStringExtra("fur") ?: "#4F7FD6"), 0xFFE8776B.toInt(), 0xFF4FA98A.toInt(), 0xFF8E6BD0.toInt())
        val size = resources.displayMetrics.widthPixels.toFloat()
        val many = maxOf(moods.size, outfits.size)
        val spots = (0 until many).map { i ->
            val critter = Critter(Look(furs[i % furs.size], outfits[i % outfits.size]))
            critter.mood = moods[i % moods.size]
            critter.level = 0.6f
            if (many == 1) Spot(critter, size / 2, size * 0.5f, size * 0.29f) else Spot(critter, size * (0.3f + 0.4f * (i % 2)), size * (0.33f + 0.39f * (i / 2)), size * 0.125f)
        }
        stage.show(spots, 1f)
        speak(spots)
    }

    private fun speak(spots: List<Spot>) {
        if (isDestroyed) return
        spots.forEach { it.critter.word() }
        stage.postDelayed({ speak(spots) }, 230)
    }
}
