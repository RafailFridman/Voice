package voice.features.settings.views

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FastRewind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import voice.core.strings.R as StringsR

@Composable
internal fun AutoRewindRow(
  autoRewindInSeconds: Int,
  adaptiveEnabled: Boolean,
  openAutoRewindDialog: () -> Unit,
) {
  ListItem(
    modifier = Modifier
      .clickable {
        openAutoRewindDialog()
      }
      .fillMaxWidth(),
    leadingContent = {
      Icon(
        imageVector = Icons.Outlined.FastRewind,
        contentDescription = stringResource(StringsR.string.pref_auto_rewind_title),
      )
    },
    headlineContent = {
      Text(text = stringResource(StringsR.string.pref_auto_rewind_title))
    },
    supportingContent = {
      val supportingText = if (adaptiveEnabled) {
        stringResource(StringsR.string.pref_auto_rewind_adaptive_enabled)
      } else {
        LocalResources.current.getQuantityString(
          StringsR.plurals.seconds,
          autoRewindInSeconds,
          autoRewindInSeconds,
        )
      }
      Text(text = supportingText)
    },
  )
}

internal data class AutoRewindDialogSettings(
  val fixedRewindSeconds: Int,
  val adaptiveEnabled: Boolean,
  val minRewindSeconds: Int,
  val maxRewindSeconds: Int,
  val maxPauseMinutes: Int,
)

@Composable
internal fun AutoRewindAmountDialog(
  currentSeconds: Int,
  adaptiveEnabled: Boolean,
  adaptiveMinSeconds: Int,
  adaptiveMaxSeconds: Int,
  adaptiveMaxPauseMinutes: Int,
  onConfirm: (AutoRewindDialogSettings) -> Unit,
  onDismiss: () -> Unit,
) {
  var fixedRewindSeconds by remember { mutableFloatStateOf(currentSeconds.toFloat()) }
  var isAdaptiveEnabled by remember { mutableStateOf(adaptiveEnabled) }
  var minRewindSeconds by remember { mutableIntStateOf(adaptiveMinSeconds) }
  var maxRewindSeconds by remember { mutableIntStateOf(adaptiveMaxSeconds.coerceAtLeast(adaptiveMinSeconds)) }
  var maxPauseMinutes by remember { mutableIntStateOf(adaptiveMaxPauseMinutes.coerceAtLeast(1)) }
  var showAdvancedOptions by remember { mutableStateOf(false) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(text = stringResource(StringsR.string.pref_auto_rewind_title))
    },
    text = {
      Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        LabeledSlider(
          title = stringResource(StringsR.string.pref_auto_rewind_title),
          value = fixedRewindSeconds.roundToInt(),
          range = 0..20,
          pluralRes = StringsR.plurals.seconds,
          onValueChange = { fixedRewindSeconds = it.toFloat() },
        )

        TextButton(onClick = { showAdvancedOptions = !showAdvancedOptions }) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(text = stringResource(StringsR.string.pref_auto_rewind_advanced_title))
            Icon(
              imageVector = if (showAdvancedOptions) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
              contentDescription = null,
            )
          }
        }

        Column(modifier = Modifier.animateContentSize()) {
          if (showAdvancedOptions) {
            Column(modifier = Modifier.padding(top = 8.dp)) {
              AdaptiveToggleRow(
                isAdaptiveEnabled = isAdaptiveEnabled,
                onToggle = { isAdaptiveEnabled = it },
              )

              LabeledSlider(
                title = stringResource(StringsR.string.pref_adaptive_min_rewind_title),
                value = minRewindSeconds,
                range = 0..120,
                pluralRes = StringsR.plurals.seconds,
                helpText = stringResource(StringsR.string.pref_adaptive_min_rewind_tooltip),
                onValueChange = { value ->
                  minRewindSeconds = value
                  if (maxRewindSeconds < minRewindSeconds) {
                    maxRewindSeconds = minRewindSeconds
                  }
                },
              )

              LabeledSlider(
                title = stringResource(StringsR.string.pref_adaptive_max_rewind_title),
                value = maxRewindSeconds,
                range = 1..300,
                pluralRes = StringsR.plurals.seconds,
                helpText = stringResource(StringsR.string.pref_adaptive_max_rewind_tooltip),
                onValueChange = { value ->
                  maxRewindSeconds = value.coerceAtLeast(minRewindSeconds)
                },
              )

              LabeledSlider(
                title = stringResource(StringsR.string.pref_adaptive_max_pause_title),
                value = maxPauseMinutes,
                range = 1..360,
                pluralRes = StringsR.plurals.minutes,
                helpText = stringResource(StringsR.string.pref_adaptive_max_pause_tooltip),
                onValueChange = { maxPauseMinutes = it },
              )
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        onClick = {
          onConfirm(
            AutoRewindDialogSettings(
              fixedRewindSeconds = fixedRewindSeconds.roundToInt(),
              adaptiveEnabled = isAdaptiveEnabled,
              minRewindSeconds = minRewindSeconds,
              maxRewindSeconds = maxRewindSeconds.coerceAtLeast(minRewindSeconds),
              maxPauseMinutes = maxPauseMinutes.coerceAtLeast(1),
            ),
          )
          onDismiss()
        },
      ) {
        Text(stringResource(StringsR.string.dialog_confirm))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(StringsR.string.dialog_cancel))
      }
    },
  )
}

@Composable
private fun AdaptiveToggleRow(
  isAdaptiveEnabled: Boolean,
  onToggle: (Boolean) -> Unit,
) {
  Column {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(
        modifier = Modifier
          .weight(1f)
          .padding(end = 16.dp),
      ) {
        Text(
          text = stringResource(StringsR.string.pref_adaptive_auto_rewind_title),
          style = MaterialTheme.typography.titleMedium,
        )
        Text(
          text = stringResource(StringsR.string.pref_adaptive_auto_rewind_summary),
          style = MaterialTheme.typography.bodyMedium,
        )
      }
      Switch(
        checked = isAdaptiveEnabled,
        onCheckedChange = onToggle,
      )
    }
    HorizontalDivider(
      modifier = Modifier.padding(horizontal = 16.dp),
    )
  }
}

@Composable
private fun LabeledSlider(
  title: String,
  value: Int,
  range: IntRange,
  pluralRes: Int,
  helpText: String? = null,
  onValueChange: (Int) -> Unit,
) {
  Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.weight(1f),
      )
      if (helpText != null) {
        var showHelp by remember { mutableStateOf(false) }
        Box {
          IconButton(
            onClick = { showHelp = true },
            modifier = Modifier.size(28.dp),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
              contentDescription = stringResource(StringsR.string.pref_setting_help_title),
              modifier = Modifier.size(18.dp),
            )
          }
          DropdownMenu(
            expanded = showHelp,
            onDismissRequest = { showHelp = false },
          ) {
            Text(
              text = helpText,
              style = MaterialTheme.typography.bodySmall,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }
        }
      }
    }
    Text(
      text = LocalResources.current.getQuantityString(
        pluralRes,
        value,
        value,
      ),
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.padding(top = 2.dp),
    )
    Slider(
      value = value.toFloat(),
      valueRange = range.first.toFloat()..range.last.toFloat(),
      onValueChange = { onValueChange(it.roundToInt()) },
    )
  }
}
