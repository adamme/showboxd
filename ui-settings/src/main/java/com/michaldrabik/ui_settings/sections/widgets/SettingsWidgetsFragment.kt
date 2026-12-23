package com.michaldrabik.ui_settings.sections.widgets

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_settings.R
import com.michaldrabik.ui_settings.databinding.FragmentSettingsWidgetsBinding
import com.michaldrabik.ui_settings.helpers.AppTheme
import com.michaldrabik.ui_settings.helpers.WidgetTransparency
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class SettingsWidgetsFragment : BaseFragment<SettingsWidgetsViewModel>(R.layout.fragment_settings_widgets) {

  override val viewModel by viewModels<SettingsWidgetsViewModel>()
  private val binding by viewBinding(FragmentSettingsWidgetsBinding::bind)

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()
    launchAndRepeatStarted(
      { viewModel.uiState.collect { render(it) } },
      doAfterLaunch = { viewModel.loadSettings() },
    )
  }

  private fun setupView() {
    with(binding) {
      settingsWidgetsLabels.onClick {
        viewModel.enableWidgetsTitles(!settingsWidgetsLabelsSwitch.isChecked, requireAppContext())
      }
    }
  }

  private fun render(uiState: SettingsWidgetsUiState) {
    uiState.run {
      with(binding) {
        settings?.let {
          settingsWidgetsLabelsSwitch.isChecked = it.widgetsShowLabel
        }
        themeWidgets?.let { theme ->
          settingsWidgetsThemeValue.setText(theme.displayName)
          settingsWidgetsTheme.onClick { showWidgetsThemeDialog(theme) }
        }
        widgetsTransparency.let { transparency ->
          settingsWidgetsTransparencyValue.setText(transparency.displayName)
          settingsWidgetsTransparency.onClick { showWidgetsTransparencyDialog(transparency) }
        }
        isPremium.let {
          settingsWidgetsTheme.alpha = 1F
          settingsWidgetsThemeValue.alpha = 1F
          settingsWidgetsTransparency.alpha = 1F
          settingsWidgetsThemeTitle.setCompoundDrawables(null, null, null, null)
          settingsWidgetsTransparencyTitle.setCompoundDrawables(null, null, null, null)
        }
      }
    }
  }

  private fun showWidgetsThemeDialog(current: AppTheme) {
    val options = listOf(AppTheme.DARK, AppTheme.LIGHT)
    val selected = options.indexOf(current).coerceAtLeast(0)
    MaterialAlertDialogBuilder(requireContext(), R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_dialog))
      .setSingleChoiceItems(options.map { getString(it.displayName) }.toTypedArray(), selected) { dialog, index ->
        if (index != selected) {
          viewModel.setWidgetsTheme(options[index], requireAppContext())
        }
        dialog.dismiss()
      }.show()
  }

  private fun showWidgetsTransparencyDialog(current: WidgetTransparency) {
    val options = WidgetTransparency.entries
    val selected = options.indexOf(current).coerceAtLeast(0)
    MaterialAlertDialogBuilder(requireContext(), R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_dialog))
      .setSingleChoiceItems(options.map { getString(it.displayName) }.toTypedArray(), selected) { dialog, index ->
        if (index != selected) {
          viewModel.setWidgetsTransparency(options[index], requireAppContext())
        }
        dialog.dismiss()
      }.show()
  }
}
