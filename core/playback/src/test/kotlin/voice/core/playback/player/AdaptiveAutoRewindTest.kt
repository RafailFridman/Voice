package voice.core.playback.player

import io.kotest.matchers.shouldBe
import org.junit.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AdaptiveAutoRewindTest {

  @Test
  fun `very short pauses rewind by 2 seconds by default`() {
    AdaptiveAutoRewind.amountForPauseDuration(0.seconds) shouldBe 2.seconds
  }

  @Test
  fun `half hour pause rewinds about half way`() {
    AdaptiveAutoRewind.amountForPauseDuration(30.minutes) shouldBe 31.seconds
  }

  @Test
  fun `one hour pause rewinds by 60 seconds`() {
    AdaptiveAutoRewind.amountForPauseDuration(1.hours) shouldBe 60.seconds
  }

  @Test
  fun `pauses beyond one hour are capped at 60 seconds`() {
    AdaptiveAutoRewind.amountForPauseDuration(5.hours) shouldBe 60.seconds
  }

  @Test
  fun `custom range and pause cap are respected`() {
    AdaptiveAutoRewind.amountForPauseDuration(
      pauseDuration = 30.minutes,
      minRewind = 10.seconds,
      maxRewind = 70.seconds,
      maxPause = 2.hours,
    ) shouldBe 25.seconds
  }
}
