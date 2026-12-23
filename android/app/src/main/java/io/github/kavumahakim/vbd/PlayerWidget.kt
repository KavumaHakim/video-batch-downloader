package io.github.kavumahakim.vbd

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.imageLoader
import coil.request.ImageRequest
import coil.transform.RoundedCornersTransformation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The song on the home screen, with like, play and next. [PlaybackService] keeps it up to date. */
@UnstableApi
class PlayerWidget : AppWidgetProvider() {

    /** What the widget shows. */
    data class Look(
        val title: String = "", val artist: String = "", val cover: String = "",
        val playing: Boolean = false, val liked: Boolean = false,
    )

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context.applicationContext, current())

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in setOf(ACTION_PLAY, ACTION_NEXT, ACTION_LIKE)) return super.onReceive(context, intent)
        val app = context.applicationContext
        val pending = goAsync()
        // A tap may be what starts the app, so the player has to be connected to first.
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        future.addListener({
            scope.launch {
                try {
                    val c = future.get()
                    PlayerConnection.restoreQueue(c)
                    when (action) {
                        ACTION_PLAY -> if (c.isPlaying) c.pause() else { c.prepare(); c.play() }
                        ACTION_NEXT -> { c.seekToNextMediaItem(); c.prepare(); c.play() }
                        ACTION_LIKE -> c.currentMediaItem?.toSong()?.let(MusicStore::toggleLike)
                    }
                    delay(2000)     // until the player's own notification keeps the app running
                } catch (e: Exception) {
                    Log.w("PlayerWidget", "Could not reach the player", e)
                } finally {
                    MediaController.releaseFuture(future)
                    pending.finish()
                }
            }
        }, ContextCompat.getMainExecutor(app))
    }

    companion object {
        private const val ACTION_PLAY = "io.github.kavumahakim.vbd.WIDGET_PLAY"
        private const val ACTION_NEXT = "io.github.kavumahakim.vbd.WIDGET_NEXT"
        private const val ACTION_LIKE = "io.github.kavumahakim.vbd.WIDGET_LIKE"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var shown: Look? = null
        private var drawing: Job? = null

        /** The song in the player, or the one it would go on with. */
        private fun current(): Look = shown ?: MusicStore.savedQueue.value?.let { q -> q.songs.getOrNull(q.index) }
            ?.let { Look(it.title, it.artist, it.artwork, false, MusicStore.isLiked(it)) } ?: Look()

        /** Called on every change in the player; draws only when something on the widget differs. */
        fun show(context: Context, look: Look) {
            if (look == shown) return
            shown = look
            draw(context.applicationContext, look)
        }

        private fun draw(app: Context, look: Look) {
            val manager = AppWidgetManager.getInstance(app) ?: return
            val widget = ComponentName(app, PlayerWidget::class.java)
            if (manager.getAppWidgetIds(widget).isEmpty()) return
            drawing?.cancel()
            drawing = scope.launch {
                manager.updateAppWidget(widget, views(app, look, null))
                if (look.cover.isEmpty()) return@launch
                // Drawn again once the cover is here; launchers refuse large pictures, so a small one.
                val cover = app.imageLoader.execute(
                    ImageRequest.Builder(app).data(look.cover).size(192).allowHardware(false)
                        .transformations(RoundedCornersTransformation(40f)).build()).drawable?.toBitmap(192, 192)
                if (cover != null) manager.updateAppWidget(widget, views(app, look, cover))
            }
        }

        internal fun views(context: Context, look: Look, cover: Bitmap?): RemoteViews {
            fun tap(action: String) = PendingIntent.getBroadcast(context, 0,
                Intent(context, PlayerWidget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
            return RemoteViews(context.packageName, R.layout.player_widget).apply {
                setTextViewText(R.id.widget_title, look.title.ifEmpty { context.getString(R.string.widget_empty) })
                setTextViewText(R.id.widget_artist, look.artist)
                setViewVisibility(R.id.widget_artist, if (look.artist.isEmpty()) View.GONE else View.VISIBLE)
                if (cover != null) setImageViewBitmap(R.id.widget_cover, cover)
                else setImageViewResource(R.id.widget_cover, R.mipmap.ic_launcher)
                setImageViewResource(R.id.widget_play, if (look.playing) androidx.media3.session.R.drawable.media3_icon_pause else androidx.media3.session.R.drawable.media3_icon_play)
                setContentDescription(R.id.widget_play, context.getString(if (look.playing) R.string.widget_pause else R.string.widget_play))
                setImageViewResource(R.id.widget_like,
                    if (look.liked) androidx.media3.session.R.drawable.media3_icon_heart_filled else androidx.media3.session.R.drawable.media3_icon_heart_unfilled)
                setContentDescription(R.id.widget_like, context.getString(if (look.liked) R.string.widget_unlike else R.string.widget_like))
                setOnClickPendingIntent(R.id.widget_play, tap(ACTION_PLAY))
                setOnClickPendingIntent(R.id.widget_next, tap(ACTION_NEXT))
                setOnClickPendingIntent(R.id.widget_like, tap(ACTION_LIKE))
                val open = Intent(context, MainActivity::class.java).putExtra(EXTRA_OPEN_PLAYER, look.title.isNotEmpty())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                setOnClickPendingIntent(android.R.id.background, PendingIntent.getActivity(context, 5, open,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
        }
    }
}
