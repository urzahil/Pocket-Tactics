package rocks.urzahil.pockettactics.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import rocks.urzahil.pockettactics.R

/** Plays the short wooden knock of a move, or the sharper one of a capture. */
class MoveSoundPlayer(context: Context) {
    private val pool = SoundPool.Builder()
        .setMaxStreams(2)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private val moveSound = pool.load(context, R.raw.move, 1)
    private val captureSound = pool.load(context, R.raw.capture, 1)

    fun play(isCapture: Boolean) {
        pool.play(if (isCapture) captureSound else moveSound, 0.8f, 0.8f, 1, 0, 1f)
    }

    fun release() = pool.release()
}

/** A [MoveSoundPlayer] for as long as [enabled] holds, or null; released when no longer needed. */
@Composable
fun rememberMoveSoundPlayer(enabled: Boolean): MoveSoundPlayer? {
    if (!enabled || LocalInspectionMode.current) return null
    val context = LocalContext.current
    val player = remember(context) { MoveSoundPlayer(context.applicationContext) }
    DisposableEffect(player) { onDispose { player.release() } }
    return player
}
