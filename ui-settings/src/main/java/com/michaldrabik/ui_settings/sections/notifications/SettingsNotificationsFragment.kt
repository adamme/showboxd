package com.michaldrabik.ui_settings.sections.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import android.provider.Settings.EXTRA_APP_PACKAGE
import android.text.format.DateFormat
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.NotificationDelay
import com.michaldrabik.ui_model.Settings
import com.michaldrabik.ui_settings.R
import com.michaldrabik.ui_settings.databinding.FragmentSettingsNotificationsBinding
import com.michaldrabik.ui_settings.sections.notifications.SettingsNotificationsUiEvent.RequestNotificationsPermission
import com.michaldrabik.ui_settings.sections.notifications.views.NotificationsRationaleView
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@SuppressLint("InlinedApi")
@AndroidEntryPoint
class SettingsNotificationsFragment :
  BaseFragment<SettingsNotificationsViewModel>(R.layout.fragment_settings_notifications) {

  override val viewModel by viewModels<SettingsNotificationsViewModel>()
  private val binding by viewBinding(FragmentSettingsNotificationsBinding::bind)

  private var notificationRationaleNotShown = false

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()
    launchAndRepeatStarted(
      { viewModel.uiState.collect { render(it) } },
      { viewModel.eventFlow.collect { handleEvent(it) } },
      doAfterLaunch = { viewModel.loadSettings(requireAppContext()) },
    )
  }

  private fun setupView() {
    with(binding) {
      settingsShowsNotifications.onClick {
        viewModel.enableNotifications(!settingsShowsNotificationsSwitch.isChecked, requireAppContext())
      }
    }
  }

  private fun showWhenToNotifyDialog(settings: Settings) {
    val options = NotificationDelay.values()
    val default = options.indexOf(settings.episodesNotificationsDelay)

    MaterialAlertDialogBuilder(requireContext(), R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_dialog))
      .setSingleChoiceItems(options.map { getString(it.stringRes) }.toTypedArray(), default) { dialog, index ->
        viewModel.setWhenToNotify(options[index])
        dialog.dismiss()
      }.show()
  }

  private fun render(uiState: SettingsNotificationsUiState) {
    uiState.run {
      settings?.let {
        renderSettings(it)
      }
      renderMovieReleasePrefs(this)
    }
  }

  private fun renderSettings(settings: Settings) {
    with(binding) {
      settingsShowsNotificationsSwitch.isChecked = settings.episodesNotificationsEnabled
      settingsWhenToNotifyValue.run {
        setText(settings.episodesNotificationsDelay.stringRes)
        settingsWhenToNotify.onClick { showWhenToNotifyDialog(settings) }
      }
    }
  }

  private fun renderMovieReleasePrefs(uiState: SettingsNotificationsUiState) {
    with(binding) {
      val categoryLabel = when {
        uiState.notifyMovieTheaters && uiState.notifyMovieVodStreaming -> "Theaters, VOD / Streaming"
        uiState.notifyMovieTheaters -> "Theaters"
        uiState.notifyMovieVodStreaming -> "VOD / Streaming"
        else -> "Off"
      }
      settingsMovieReleaseCategoriesValue.text = categoryLabel
      settingsMovieReleaseCategories.onClick {
        showMovieReleaseCategoriesDialog(
          theaters = uiState.notifyMovieTheaters,
          vodStreaming = uiState.notifyMovieVodStreaming,
        )
      }

      val localTime = LocalTime.of(uiState.movieReleaseNotifyHour, uiState.movieReleaseNotifyMinute)
      val is24Hour = DateFormat.is24HourFormat(requireContext())
      val formatter = DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a", Locale.getDefault())
      settingsMovieReleaseTimeValue.text = localTime.format(formatter)
      settingsMovieReleaseTime.onClick {
        showMovieReleaseTimeDialog(
          hour = uiState.movieReleaseNotifyHour,
          minute = uiState.movieReleaseNotifyMinute,
        )
      }
    }
  }

  private fun showMovieReleaseCategoriesDialog(
    theaters: Boolean,
    vodStreaming: Boolean,
  ) {
    val labels = arrayOf("Theaters", "VOD / Streaming")
    val checked = booleanArrayOf(theaters, vodStreaming)
    MaterialAlertDialogBuilder(requireContext(), R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_dialog))
      .setTitle("Movie Release Categories")
      .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
        checked[which] = isChecked
      }
      .setPositiveButton("Save") { _, _ ->
        viewModel.setMovieReleaseCategories(
          theaters = checked[0],
          vodStreaming = checked[1],
        )
      }
      .setNegativeButton(R.string.textCancel, null)
      .show()
  }

  private fun showMovieReleaseTimeDialog(
    hour: Int,
    minute: Int,
  ) {
    TimePickerDialog(
      requireContext(),
      { _, selectedHour, selectedMinute ->
        viewModel.setMovieReleaseTime(selectedHour, selectedMinute)
      },
      hour,
      minute,
      DateFormat.is24HourFormat(requireContext()),
    ).show()
  }

  private fun handleEvent(event: Event<*>) {
    when (event) {
      is RequestNotificationsPermission -> {
        if (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
          showNotificationsRationaleDialog()
        } else {
          notificationRationaleNotShown = true
          requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
      }
    }
  }

  private fun showNotificationsRationaleDialog() {
    val context = requireContext()
    val view = NotificationsRationaleView(context)
    MaterialAlertDialogBuilder(context, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, R.drawable.bg_dialog))
      .setView(view)
      .setPositiveButton(R.string.textYes) { _, _ ->
        requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }.setNegativeButton(R.string.textCancel) { _, _ -> }
      .show()
  }

  private val requestPermissionLauncher = registerForActivityResult(RequestPermission()) { isGranted ->
    if (isGranted) {
      viewModel.enableNotifications(true, requireAppContext())
    } else if (notificationRationaleNotShown) {
      val intent = Intent(ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(EXTRA_APP_PACKAGE, requireAppContext().packageName)
      }
      runCatching { startActivity(intent) }
      notificationRationaleNotShown = false
    }
  }
}
