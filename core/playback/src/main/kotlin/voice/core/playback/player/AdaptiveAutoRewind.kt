package voice.core.playback.player

import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

internal object AdaptiveAutoRewind {

  val defaultMinRewind = 2.seconds
  val defaultMaxRewind = 60.seconds
  val defaultMaxPause = 1.hours

  fun amountForPauseDuration(
    pauseDuration: Duration,
    minRewind: Duration = defaultMinRewind,
    maxRewind: Duration = defaultMaxRewind,
    maxPause: Duration = defaultMaxPause,
  ): Duration {
    val clampedMinRewind = minRewind.coerceAtLeast(Duration.ZERO)
    val clampedMaxRewind = maxRewind.coerceAtLeast(clampedMinRewind)
    val clampedMaxPause = maxPause.coerceAtLeast(1.seconds)
    if (pauseDuration <= Duration.ZERO) {
      return clampedMinRewind
    }
    val clampedPauseDuration = pauseDuration.coerceAtMost(clampedMaxPause)
    val ratio = clampedPauseDuration / clampedMaxPause
    val minSeconds = clampedMinRewind.inWholeSeconds
    val maxSeconds = clampedMaxRewind.inWholeSeconds
    val interpolatedSeconds = minSeconds + ((maxSeconds - minSeconds).toDouble() * ratio).roundToLong()
    return interpolatedSeconds.seconds
  }
}
