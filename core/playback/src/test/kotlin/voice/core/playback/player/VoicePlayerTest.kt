package voice.core.playback.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.kotest.matchers.Matcher
import io.kotest.matchers.MatcherResult
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ChapterMark
import voice.core.data.MarkData
import voice.core.logging.api.LogWriter
import voice.core.logging.api.Logger
import voice.core.playback.MemoryDataStore
import voice.core.playback.session.MediaId
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.search.book
import voice.core.playback.session.toMediaIdOrNull
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class VoicePlayerTest {

  init {
    Logger.install(
      object : LogWriter {
        override fun log(
          severity: Logger.Severity,
          message: String,
          throwable: Throwable?,
        ) {
          println("$severity: $message")
          throwable?.printStackTrace()
        }
      },
    )
  }

  private val seekTimeStore = MemoryDataStore(2)
  private val autoRewindAmountStore = MemoryDataStore(2)
  private val adaptiveAutoRewindStore = MemoryDataStore(false)
  private val adaptiveAutoRewindMinStore = MemoryDataStore(2)
  private val adaptiveAutoRewindMaxStore = MemoryDataStore(60)
  private val adaptiveAutoRewindMaxPauseMinutesStore = MemoryDataStore(60)

  private val internalPlayer = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
    .setMediaSourceFactory(
      mockk {
        every { createMediaSource(any()) } answers {
          val mediaItem = arg<MediaItem>(0)
          val mediaId = mediaItem.mediaId
          val chapter = currentBook.chapters.single {
            it.id == (mediaId.toMediaIdOrNull()!! as MediaId.Chapter).chapterId
          }
          FakeMediaSource(
            FakeTimeline(
              FakeTimeline.TimelineWindowDefinition.Builder()
                .setPeriodCount(1)
                .setSeekable(true)
                .setDurationUs(TimeUnit.MILLISECONDS.toMicros(chapter.duration))
                .setMediaItem(mediaItem)
                .build(),
            ),
          )
        }
      },
    )
    .build()

  private val scope = TestScope()
  private val mediaItemProvider = MediaItemProvider(mockk(), mockk(), mockk(), mockk(), mockk(), mockk())
  private val bookId = BookId(UUID.randomUUID().toString())
  private var beforeRepoGet: suspend () -> Unit = {}
  private lateinit var currentBook: Book
  private val player = VoicePlayer(
    player = internalPlayer,
    repo = mockk {
      coEvery { this@mockk.get(any()) } coAnswers {
        beforeRepoGet()
        if (firstArg<BookId>() == currentBook.id) currentBook else null
      }
      coEvery { updateBook(any(), any()) } answers {
        if (firstArg<BookId>() == currentBook.id) {
          val update = secondArg<(BookContent) -> BookContent>()
          currentBook = currentBook.update(update)
        }
      }
    },
    currentBookStoreId = mockk {
      every { data } returns flowOf(bookId)
    },
    seekTimeStore = seekTimeStore,
    autoRewindAmountStore = autoRewindAmountStore,
    adaptiveAutoRewindStore = adaptiveAutoRewindStore,
    adaptiveAutoRewindMinStore = adaptiveAutoRewindMinStore,
    adaptiveAutoRewindMaxStore = adaptiveAutoRewindMaxStore,
    adaptiveAutoRewindMaxPauseMinutesStore = adaptiveAutoRewindMaxPauseMinutesStore,
    scope = scope,
    chapterRepo = mockk {
      coEvery { this@mockk.get(any()) } answers {
        currentBook.chapters.single { it.id == firstArg() }
      }
    },
    mediaItemProvider = mediaItemProvider,
    volumeGain = mockk(relaxed = true),
    sleepTimer = mockk(relaxed = true),
    analytics = mockk(relaxed = true),
  )

  @Test
  fun `seekToNext does not clip`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 19_999, name = null),
          ChapterMark(startMs = 20_000, endMs = 30_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 19_999, name = null),
          ChapterMark(startMs = 20_000, endMs = 30_000, name = null),
        ),
      ),
    )

    seekTimeStore.updateData { 7 }

    player.prepare()
    awaitReady()
    player.shouldHavePosition(0, 0)

    player.seekToNext()
    player.shouldHavePosition(0, 7_000)

    player.seekToNext()
    player.shouldHavePosition(0, 14_000)

    player.seekToNext()
    player.shouldHavePosition(0, 21_000)

    player.seekToNext()
    player.shouldHavePosition(0, 28_000)

    player.seekToNext()
    player.shouldHavePosition(1, 5_000)

    player.seekToNext()
    player.shouldHavePosition(1, 12_000)
  }

  @Test
  fun `seekToPrevious does not clip`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 4_999, name = null),
          ChapterMark(startMs = 5_000, endMs = 12_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 4_999, name = null),
          ChapterMark(startMs = 5_000, endMs = 12_001, name = null),
        ),
      ),
    )

    seekTimeStore.updateData { 5 }

    player.seekTo(1, 12_000)
    player.prepare()
    awaitReady()

    player.shouldHavePosition(1, 12_000)

    player.seekToPrevious()
    player.shouldHavePosition(1, 7_000)

    player.seekToPrevious()
    player.shouldHavePosition(1, 2_000)

    player.seekToPrevious()
    player.shouldHavePosition(0, 9_000)

    player.seekToPrevious()
    player.shouldHavePosition(0, 4_000)

    player.seekToPrevious()
    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `forceSeekToNext jumps to chapters`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.prepare()
    awaitReady()
    player.shouldHavePosition(0, 0)

    player.forceSeekToNext()
    player.shouldHavePosition(0, 12_000)

    player.forceSeekToNext()
    player.shouldHavePosition(1, 0)

    player.forceSeekToNext()
    player.shouldHavePosition(1, 12_000)

    player.forceSeekToNext()
    player.shouldHavePosition(1, 12_000)
  }

  @Test
  fun `forceSeekToPrevious jumps to chapters`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(1, 18_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(1, 18_000)

    player.forceSeekToPrevious()
    player.shouldHavePosition(1, 12_000)

    player.forceSeekToPrevious()
    player.shouldHavePosition(1, 0)

    player.forceSeekToPrevious()
    player.shouldHavePosition(0, 12_000)

    player.forceSeekToPrevious()
    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `forceSeekToPrevious jumps to previous chapter when in the 2s window`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(1, 13_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(1, 13_000)

    player.forceSeekToPrevious()
    player.shouldHavePosition(1, 0)

    player.seekTo(1, 1_000)
    player.forceSeekToPrevious()
    player.shouldHavePosition(0, 12_000)
  }

  private fun TestScope.setMediaItems(chapters: List<Chapter>) {
    currentBook = book(chapters, bookId)
    player.setMediaItem(mediaItemProvider.mediaItem(currentBook))
    runCurrent()
  }

  @Test
  fun `forceSeekToPrevious jumps to chapter start when outside the 2s window`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(1, 15_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(1, 15_000)

    player.forceSeekToPrevious()
    player.shouldHavePosition(1, 12_000)

    player.seekTo(1, 5_000)
    player.forceSeekToPrevious()
    player.shouldHavePosition(1, 0)
  }

  @Test
  fun `resume rewinds by fixed amount when adaptive is disabled`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 30_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 3 }
    adaptiveAutoRewindStore.updateData { false }

    player.prepare()
    awaitReady()

    player.seekTo(0, 10_000)
    player.pause()
    player.play()

    player.shouldHavePosition(0, 7_000)
  }

  @Test
  fun `pause persists current position with pause metadata`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 30_000, name = null),
        ),
      ),
    )
    player.prepare()
    awaitReady()

    player.seekTo(0, 10_000)
    player.pause()
    advanceUntilIdle()

    currentBook.content.positionInChapter shouldBe 10_000
    currentBook.content.pausedPositionInChapterMs shouldBe 10_000
    currentBook.content.pausedAtEpochMs shouldNotBe null
  }

  @Test
  fun `quick resume uses adaptive minimum rewind`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 30_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 1 }
    adaptiveAutoRewindStore.updateData { true }
    adaptiveAutoRewindMinStore.updateData { 5 }
    adaptiveAutoRewindMaxStore.updateData { 60 }
    adaptiveAutoRewindMaxPauseMinutesStore.updateData { 60 }

    player.prepare()
    awaitReady()

    player.seekTo(0, 10_000)
    player.pause()
    player.play()

    player.shouldHavePosition(0, 5_000)
  }

  @Test
  fun `resume does not rewind if position changed while paused`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 30_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 3 }
    adaptiveAutoRewindStore.updateData { false }

    player.prepare()
    awaitReady()

    player.seekTo(0, 10_000)
    player.pause()
    player.seekTo(0, 9_000)
    player.play()

    player.shouldHavePosition(0, 9_000)
  }

  @Test
  fun `resume rewind is clamped to chapter mark start`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 5 }
    adaptiveAutoRewindStore.updateData { false }

    player.prepare()
    awaitReady()

    player.seekTo(0, 12_500)
    player.pause()
    player.play()

    player.shouldHavePosition(0, 12_000)
  }

  @Test
  fun `resume rewinds from persisted pause info and clears it`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 30_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 3 }
    adaptiveAutoRewindStore.updateData { false }

    player.prepare()
    awaitReady()

    player.seekTo(0, 10_000)
    currentBook = currentBook.update {
      it.copy(
        pausedAtEpochMs = Instant.now().minusSeconds(3_600).toEpochMilli(),
        pausedPositionInChapterMs = 10_000,
      )
    }

    player.play()

    player.shouldHavePosition(0, 7_000)
    currentBook.content.pausedAtEpochMs shouldBe null
    currentBook.content.pausedPositionInChapterMs shouldBe null
  }

  @Test
  fun `resume waits for rewind before starting playback`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 30_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 3 }
    adaptiveAutoRewindStore.updateData { false }

    player.prepare()
    awaitReady()

    player.seekTo(0, 10_000)
    currentBook = currentBook.update {
      it.copy(
        pausedAtEpochMs = Instant.now().minusSeconds(3_600).toEpochMilli(),
        pausedPositionInChapterMs = 10_000,
      )
    }

    val resumeReadAllowed = CompletableDeferred<Unit>()
    beforeRepoGet = { resumeReadAllowed.await() }

    player.play()
    runCurrent()

    internalPlayer.playWhenReady shouldBe false
    internalPlayer.currentPosition shouldBe 10_000

    beforeRepoGet = {}
    resumeReadAllowed.complete(Unit)

    player.shouldHavePosition(0, 7_000)
    internalPlayer.playWhenReady shouldBe true
  }

  @Test
  fun `resume rewind survives play before ready`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 30_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 3 }
    adaptiveAutoRewindStore.updateData { false }

    currentBook = currentBook.update {
      it.copy(
        currentChapter = currentBook.chapters.first().id,
        positionInChapter = 10_000,
        pausedAtEpochMs = Instant.now().minusSeconds(3_600).toEpochMilli(),
        pausedPositionInChapterMs = 10_000,
      )
    }
    player.setMediaItem(mediaItemProvider.mediaItem(currentBook))
    runCurrent()

    player.prepare()
    player.play()
    awaitReady()

    player.shouldHavePosition(0, 7_000)
    currentBook.content.pausedAtEpochMs shouldBe null
    currentBook.content.pausedPositionInChapterMs shouldBe null
  }

  @Test
  fun `resume rewinds when restored position has tolerated drift`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 30_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 3 }
    adaptiveAutoRewindStore.updateData { false }

    currentBook = currentBook.update {
      it.copy(
        currentChapter = currentBook.chapters.first().id,
        positionInChapter = 10_600,
        pausedAtEpochMs = Instant.now().minusSeconds(3_600).toEpochMilli(),
        pausedPositionInChapterMs = 10_000,
      )
    }
    player.setMediaItem(mediaItemProvider.mediaItem(currentBook))
    runCurrent()
    player.prepare()
    awaitReady()

    player.play()

    player.shouldHavePosition(0, 7_600)
  }

  @Test
  fun `resume does not rewind when restored position drifts backward by 5 seconds`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 60_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 3 }
    adaptiveAutoRewindStore.updateData { false }

    currentBook = currentBook.update {
      it.copy(
        currentChapter = currentBook.chapters.first().id,
        positionInChapter = 15_000,
        pausedAtEpochMs = Instant.now().minusSeconds(3_600).toEpochMilli(),
        pausedPositionInChapterMs = 20_000,
      )
    }
    player.setMediaItem(mediaItemProvider.mediaItem(currentBook))
    runCurrent()
    player.prepare()
    awaitReady()

    player.play()

    player.shouldHavePosition(0, 15_000)
    currentBook.content.pausedAtEpochMs shouldBe null
    currentBook.content.pausedPositionInChapterMs shouldBe null
  }

  @Test
  fun `resume does not rewind when restored position moved far forward`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 60_000, name = null),
        ),
      ),
    )
    autoRewindAmountStore.updateData { 3 }
    adaptiveAutoRewindStore.updateData { false }

    currentBook = currentBook.update {
      it.copy(
        currentChapter = currentBook.chapters.first().id,
        positionInChapter = 25_000,
        pausedAtEpochMs = Instant.now().minusSeconds(3_600).toEpochMilli(),
        pausedPositionInChapterMs = 10_000,
      )
    }
    player.setMediaItem(mediaItemProvider.mediaItem(currentBook))
    runCurrent()
    player.prepare()
    awaitReady()

    player.play()

    player.shouldHavePosition(0, 25_000)
    currentBook.content.pausedAtEpochMs shouldBe null
    currentBook.content.pausedPositionInChapterMs shouldBe null
  }

  private fun chapter(vararg marks: ChapterMark): Chapter {
    return Chapter(
      id = ChapterId(UUID.randomUUID().toString()),
      name = "chapter",
      duration = marks.maxOf { it.endMs },
      fileLastModified = Instant.EPOCH,
      markData = marks.map {
        MarkData(it.startMs, it.name ?: "mark ")
      },
    )
  }

  private fun awaitReady() {
    TestPlayerRunHelper.runUntilPlaybackState(internalPlayer, Player.STATE_READY)
  }

  @IgnorableReturnValue
  private fun Player.shouldHavePosition(
    currentMediaItemIndex: Int,
    currentPosition: Long,
  ): Player {
    scope.advanceUntilIdle()
    this should havePosition(currentMediaItemIndex, currentPosition)
    return this
  }
}

private fun havePosition(
  currentMediaItemIndex: Int,
  currentPosition: Long,
) = object : Matcher<Player> {
  override fun test(value: Player): MatcherResult {
    val actualCurrentMediaItemIndex = value.currentMediaItemIndex
    val actualCurrentPosition = value.currentPosition
    return MatcherResult(
      passed = actualCurrentMediaItemIndex == currentMediaItemIndex && actualCurrentPosition == currentPosition,
      failureMessageFn = {
        "position was ($actualCurrentMediaItemIndex,$actualCurrentPosition) but we expected ($currentMediaItemIndex,$currentPosition)"
      },
      negatedFailureMessageFn = { "position should not be ($actualCurrentMediaItemIndex,$actualCurrentPosition)" },
    )
  }
}
