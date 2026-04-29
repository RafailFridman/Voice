package voice.core.playback.player

import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import voice.core.analytics.api.Analytics
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ChapterRepo
import voice.core.data.store.AdaptiveAutoRewindMaxPauseMinutesStore
import voice.core.data.store.AdaptiveAutoRewindMaxStore
import voice.core.data.store.AdaptiveAutoRewindMinStore
import voice.core.data.store.AdaptiveAutoRewindStore
import voice.core.data.store.AutoRewindAmountStore
import voice.core.data.store.CurrentBookStore
import voice.core.data.store.SeekTimeStore
import voice.core.logging.api.Logger
import voice.core.playback.misc.Decibel
import voice.core.playback.misc.VolumeGain
import voice.core.playback.session.MediaId
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.toMediaIdOrNull
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerState
import java.time.Instant
import kotlin.math.absoluteValue
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Inject
class VoicePlayer(
  private val player: Player,
  private val repo: BookRepository,
  @CurrentBookStore
  private val currentBookStoreId: DataStore<BookId?>,
  @SeekTimeStore
  private val seekTimeStore: DataStore<Int>,
  @AutoRewindAmountStore
  private val autoRewindAmountStore: DataStore<Int>,
  @AdaptiveAutoRewindStore
  private val adaptiveAutoRewindStore: DataStore<Boolean>,
  @AdaptiveAutoRewindMinStore
  private val adaptiveAutoRewindMinStore: DataStore<Int>,
  @AdaptiveAutoRewindMaxStore
  private val adaptiveAutoRewindMaxStore: DataStore<Int>,
  @AdaptiveAutoRewindMaxPauseMinutesStore
  private val adaptiveAutoRewindMaxPauseMinutesStore: DataStore<Int>,
  private val mediaItemProvider: MediaItemProvider,
  private val scope: CoroutineScope,
  private val chapterRepo: ChapterRepo,
  private val volumeGain: VolumeGain,
  private val sleepTimer: SleepTimer,
  private val analytics: Analytics,
) : ForwardingPlayer(player) {

  private var pauseInfoBookIdInThisProcess: BookId? = null
  private var pauseInfoPersistenceJob: Job? = null
  private var rewindOnResumeJob: Job? = null

  fun forceSeekToNext() {
    scope.launch {
      val currentMediaItem = player.currentMediaItem ?: return@launch
      val marks = currentMediaItem.chapter()?.chapterMarks ?: return@launch
      val currentMarkIndex = marks.indexOfFirst { mark ->
        player.currentPosition in mark.startMs..mark.endMs
      }
      val nextMark = marks.getOrNull(currentMarkIndex + 1)
      if (nextMark != null) {
        player.seekTo(nextMark.startMs)
      } else {
        player.seekToNext()
      }
    }
  }

  private suspend fun MediaItem.chapter(): Chapter? {
    val mediaId = mediaId.toMediaIdOrNull() ?: return null
    if (mediaId !is MediaId.Chapter) return null
    return chapterRepo.get(mediaId.chapterId)
  }

  fun forceSeekToPrevious() {
    scope.launch {
      val currentMediaItem = player.currentMediaItem ?: return@launch
      val marks = currentMediaItem.chapter()?.chapterMarks ?: return@launch
      val currentPosition = player.currentPosition
      val currentMark = marks.firstOrNull { mark ->
        currentPosition in mark.startMs..mark.endMs
      } ?: marks.last()

      if (currentPosition - currentMark.startMs > THRESHOLD_FOR_BACK_SEEK_MS) {
        player.seekTo(currentMark.startMs)
      } else {
        val currentMarkIndex = marks.indexOf(currentMark)
        val previousMark = marks.getOrNull(currentMarkIndex - 1)
        if (previousMark != null) {
          player.seekTo(previousMark.startMs)
        } else {
          val currentMediaItemIndex = player.currentMediaItemIndex
          if (currentMediaItemIndex > 0) {
            val previousMediaItemIndex = currentMediaItemIndex - 1
            val previousMediaItemMarks = player.getMediaItemAt(previousMediaItemIndex).chapter()?.chapterMarks
              ?: return@launch
            player.seekTo(previousMediaItemIndex, previousMediaItemMarks.last().startMs)
          } else {
            player.seekTo(0)
          }
        }
      }
    }
  }

  override fun getAvailableCommands(): Player.Commands {
    // On Android 13, the notification always shows the "skip to next" and "skip to previous"
    // actions.
    // However these are also used internally when seeking for example through a bluetooth headset
    // We use these and delegate them to fast forward / rewind.
    // The player however only advertises the seek to next and previous item in the case
    // that it's not the first or last track. Therefore we manually advertise that these
    // are available.
    return super.getAvailableCommands()
      .buildUpon()
      .addAll(
        COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        COMMAND_SEEK_TO_PREVIOUS,
        COMMAND_SEEK_TO_NEXT,
        COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
      )
      .build()
  }

  override fun seekToPreviousMediaItem() {
    seekBack()
  }

  override fun seekToNextMediaItem() {
    seekForward()
  }

  override fun seekToPrevious() {
    seekBack()
  }

  override fun seekToNext() {
    seekForward()
  }

  override fun seekBack() {
    scope.launch {
      val skipAmount = seekTimeStore.data.first().seconds

      val currentPosition = player.currentPosition.takeUnless { it == C.TIME_UNSET }
        ?.milliseconds
        ?.coerceAtLeast(ZERO)
        ?: return@launch

      val newPosition = currentPosition - skipAmount
      if (newPosition < ZERO) {
        val previousMediaItemIndex = previousMediaItemIndex.takeUnless { it == C.INDEX_UNSET }
        if (previousMediaItemIndex == null) {
          player.seekTo(0)
        } else {
          val previousMediaItem = player.getMediaItemAt(previousMediaItemIndex)
          val chapter = previousMediaItem.chapter() ?: return@launch
          val previousMediaItemDuration = chapter.duration.milliseconds
          player.seekTo(previousMediaItemIndex, (previousMediaItemDuration - newPosition.absoluteValue).inWholeMilliseconds)
        }
      } else {
        player.seekTo(newPosition.inWholeMilliseconds)
      }
    }
  }

  override fun seekForward() {
    scope.launch {
      val skipAmount = seekTimeStore.data.first().seconds

      val currentPosition = player.currentPosition.takeUnless { it == C.TIME_UNSET }
        ?.milliseconds
        ?.coerceAtLeast(ZERO)
        ?: return@launch
      val newPosition = currentPosition + skipAmount

      val duration = player.duration.takeUnless { it == C.TIME_UNSET }
        ?.milliseconds
        ?: return@launch

      if (newPosition > duration) {
        val nextMediaItemIndex = nextMediaItemIndex.takeUnless { it == C.INDEX_UNSET }
          ?: return@launch
        player.seekTo(nextMediaItemIndex, (duration - newPosition).absoluteValue.inWholeMilliseconds)
      } else {
        player.seekTo(newPosition.inWholeMilliseconds)
      }
    }
  }

  override fun play() {
    playWhenReady = true
  }

  override fun setPlayWhenReady(playWhenReady: Boolean) {
    Logger.d("setPlayWhenReady=$playWhenReady")
    analytics.event(if (playWhenReady) "play" else "pause")

    if (playWhenReady) {
      rewindOnResumeJob?.cancel()
      rewindOnResumeJob = scope.launch {
        pauseInfoPersistenceJob?.join()
        applyRewindOnResumeIfNeeded()
        ensureActive()
        super@VoicePlayer.setPlayWhenReady(true)
      }
      updateLastPlayedAt()
    } else {
      rewindOnResumeJob?.cancel()
      pauseInfoPersistenceJob?.cancel()
      val pauseSnapshot = pauseSnapshot()
      pauseInfoPersistenceJob = scope.launch {
        persistPauseInfoForCurrentBook(pauseSnapshot)
      }
      super.setPlayWhenReady(false)
    }
  }

  override fun pause() {
    playWhenReady = false
  }

  private suspend fun applyRewindOnResumeIfNeeded() {
    val bookId = currentBookStoreId.data.first() ?: return
    val bookContent = repo.get(bookId)?.content ?: return
    val pausedAtEpochMs = bookContent.pausedAtEpochMs
    val positionOnPauseMs = bookContent.pausedPositionInChapterMs

    if (pausedAtEpochMs == null || positionOnPauseMs == null) {
      if (pausedAtEpochMs != null || positionOnPauseMs != null) {
        clearPersistedPauseInfo(bookId)
      }
      return
    }

    val currentPosition = player.currentPosition
      .takeUnless { it == C.TIME_UNSET || it < 0 }
      ?.milliseconds
      ?.coerceAtLeast(ZERO)
      ?: run {
        clearPersistedPauseInfo(bookId)
        return
      }

    if (currentPosition <= ZERO) {
      clearPersistedPauseInfo(bookId)
      return
    }

    if ((currentPosition.inWholeMilliseconds - positionOnPauseMs).absoluteValue > POSITION_CHANGE_TOLERANCE_MS) {
      // Position changed while paused (for example sleep timer rewind or manual seek). Avoid
      // applying another rewind on resume.
      clearPersistedPauseInfo(bookId)
      return
    }

    val autoRewindAmount = if (adaptiveAutoRewindStore.data.first()) {
      val pauseDuration = (Instant.now().toEpochMilli() - pausedAtEpochMs)
        .coerceAtLeast(0)
        .milliseconds
      val settings = AdaptiveAutoRewindSettings(
        minRewindSeconds = adaptiveAutoRewindMinStore.data.first(),
        maxRewindSeconds = adaptiveAutoRewindMaxStore.data.first(),
        maxPauseMinutes = adaptiveAutoRewindMaxPauseMinutesStore.data.first(),
      )
      AdaptiveAutoRewind.amountForPauseDuration(
        pauseDuration = pauseDuration,
        minRewind = settings.minRewindSeconds.coerceAtLeast(0).seconds,
        maxRewind = settings.maxRewindSeconds.coerceAtLeast(settings.minRewindSeconds).seconds,
        maxPause = settings.maxPauseMinutes.coerceAtLeast(1).minutes,
      )
    } else {
      autoRewindAmountStore.data.first().seconds
    }

    if (autoRewindAmount > ZERO) {
      seekTo(rewindedPosition(currentPosition, autoRewindAmount))
    }
    clearPersistedPauseInfo(bookId)
  }

  private suspend fun rewindedPosition(
    currentPosition: kotlin.time.Duration,
    rewindAmount: kotlin.time.Duration,
  ): Long {
    val minimumPosition = currentChapterMarkStartPosition(currentPosition.inWholeMilliseconds)
    return (currentPosition - rewindAmount)
      .coerceAtLeast(minimumPosition)
      .inWholeMilliseconds
  }

  private suspend fun currentChapterMarkStartPosition(currentPositionMs: Long): kotlin.time.Duration {
    val currentMediaItem = player.currentMediaItem ?: return ZERO
    val chapterMarks = currentMediaItem.chapter()?.chapterMarks ?: return ZERO
    val currentMark = chapterMarks.firstOrNull { currentPositionMs in it.startMs..it.endMs } ?: return ZERO
    return currentMark.startMs.milliseconds
  }

  private fun pauseSnapshot(): PauseSnapshot {
    val chapterMediaId = player.currentMediaItem?.mediaId?.toMediaIdOrNull() as? MediaId.Chapter
    val pausePositionMs = player.currentPosition.takeUnless { it == C.TIME_UNSET || it < 0 }
    return PauseSnapshot(
      bookId = chapterMediaId?.bookId,
      chapterId = chapterMediaId?.chapterId,
      pausedPositionMs = pausePositionMs,
      pausedAtEpochMs = Instant.now().toEpochMilli(),
    )
  }

  private suspend fun persistPauseInfoForCurrentBook(snapshot: PauseSnapshot) {
    val bookId = snapshot.bookId ?: currentBookStoreId.data.first() ?: return
    val pausePositionMs = snapshot.pausedPositionMs
    if (pausePositionMs == null) {
      clearPersistedPauseInfo(bookId)
      return
    }

    repo.updateBook(bookId) {
      it.copy(
        currentChapter = snapshot.chapterId
          ?.takeIf { chapterId -> chapterId in it.chapters }
          ?: it.currentChapter,
        positionInChapter = pausePositionMs,
        pausedAtEpochMs = snapshot.pausedAtEpochMs,
        pausedPositionInChapterMs = pausePositionMs,
      )
    }
    pauseInfoBookIdInThisProcess = bookId
  }

  private suspend fun clearPersistedPauseInfo(bookId: BookId) {
    repo.updateBook(bookId) {
      if (it.pausedAtEpochMs == null && it.pausedPositionInChapterMs == null) {
        it
      } else {
        it.copy(
          pausedAtEpochMs = null,
          pausedPositionInChapterMs = null,
        )
      }
    }
    if (pauseInfoBookIdInThisProcess == bookId) {
      pauseInfoBookIdInThisProcess = null
    }
  }

  private fun updateLastPlayedAt() {
    scope.launch {
      currentBookStoreId.data.first()?.let { bookId ->
        repo.updateBook(bookId) {
          val lastPlayedAt = Instant.now()
          Logger.v("Update ${it.name}: lastPlayedAt to $lastPlayedAt")
          it.copy(lastPlayedAt = lastPlayedAt)
        }
      }
    }
  }

  override fun getPlaybackState(): Int = when (val state = super.getPlaybackState()) {
    // redirect buffering to ready to prevent visual artifacts on seeking
    STATE_BUFFERING -> STATE_READY
    else -> state
  }

  override fun setMediaItem(
    mediaItem: MediaItem,
    startPositionMs: Long,
  ) {
    setBook(mediaItem)
  }

  override fun setMediaItem(
    mediaItem: MediaItem,
    resetPosition: Boolean,
  ) {
    setBook(mediaItem)
  }

  override fun setMediaItems(mediaItems: List<MediaItem>) {
    val first = mediaItems.firstOrNull() ?: return
    setBook(first)
  }

  override fun setMediaItems(
    mediaItems: List<MediaItem>,
    resetPosition: Boolean,
  ) {
    val first = mediaItems.firstOrNull() ?: return
    setBook(first)
  }

  override fun setMediaItem(mediaItem: MediaItem) {
    setBook(mediaItem)
  }

  override fun setMediaItems(
    mediaItems: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
  ) {
    val first = mediaItems.firstOrNull() ?: return
    setBook(first)
  }

  private fun setBook(mediaItem: MediaItem) {
    Logger.v("setBook(${mediaItem.mediaId})")
    val mediaId = mediaItem.mediaId.toMediaIdOrNull()
    if (mediaId != null) {
      if (mediaId is MediaId.Book) {
        val book = runBlocking {
          repo.get(mediaId.id)
        }
        if (book != null) {
          player.setPlaybackSpeed(book.content.playbackSpeed)
          setSkipSilenceEnabled(book.content.skipSilence)
          volumeGain.gain = Decibel(book.content.gain)
          val chapters = mediaItemProvider.chapters(book)
          player.setMediaItems(
            chapters,
            book.content.currentChapterIndex,
            book.content.positionInChapter,
          )
          registerChapterMarkCallbacks(book.chapters)
        }
      } else {
        Logger.w("Unexpected mediaId=$mediaId")
      }
    }
  }

  private fun registerChapterMarkCallbacks(chapters: List<Chapter>) {
    if (player is ExoPlayer) {
      val boundaryHandler = PlayerMessage.Target { _, payload ->
        if (payload is ChapterPausePayload &&
          payload != ChapterPausePayload.Zero &&
          sleepTimer.state.value is SleepTimerState.Enabled.WithEndOfChapter
        ) {
          Logger.v("Chapter mark reached at $payload, pausing as per sleep timer")
          player.seekTo(payload.chapterIndex, payload.positionMs)
          player.pause()
          sleepTimer.disable()
        }
      }
      chapters.forEachIndexed { chapterIndex, chapter ->
        chapter.chapterMarks.forEach { chapterMark ->
          player.createMessage(boundaryHandler)
            .setPosition(chapterIndex, chapterMark.startMs + 1)
            .setPayload(ChapterPausePayload(chapterIndex, chapterMark.startMs))
            .setDeleteAfterDelivery(false)
            .setLooper(Looper.getMainLooper())
            .send()
        }
      }
    }
  }

  private data class ChapterPausePayload(
    val chapterIndex: Int,
    val positionMs: Long,
  ) {
    companion object {
      val Zero = ChapterPausePayload(0, 0L)
    }
  }

  override fun setPlaybackSpeed(speed: Float) {
    super.setPlaybackSpeed(speed)
    scope.launch {
      updateBook { it.copy(playbackSpeed = speed) }
    }
  }

  fun setSkipSilenceEnabled(enabled: Boolean) {
    scope.launch {
      updateBook { it.copy(skipSilence = enabled) }
    }
    if (player is ExoPlayer) {
      player.skipSilenceEnabled = enabled
    }
  }

  fun setGain(gain: Decibel) {
    volumeGain.gain = gain
    scope.launch {
      updateBook { it.copy(gain = gain.value) }
    }
  }

  private suspend fun updateBook(update: (BookContent) -> BookContent) {
    val bookId = currentBookStoreId.data.first() ?: return
    repo.updateBook(bookId, update)
  }
}

private const val THRESHOLD_FOR_BACK_SEEK_MS = 2000
private const val POSITION_CHANGE_TOLERANCE_MS = 600

private data class PauseSnapshot(
  val bookId: BookId?,
  val chapterId: ChapterId?,
  val pausedPositionMs: Long?,
  val pausedAtEpochMs: Long,
)

private data class AdaptiveAutoRewindSettings(
  val minRewindSeconds: Int,
  val maxRewindSeconds: Int,
  val maxPauseMinutes: Int,
)
