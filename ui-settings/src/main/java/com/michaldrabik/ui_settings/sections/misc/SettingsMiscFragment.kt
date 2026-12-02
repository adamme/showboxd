package com.michaldrabik.ui_settings.sections.misc

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_settings.BuildConfig
import com.michaldrabik.ui_settings.R
import com.michaldrabik.ui_settings.databinding.FragmentSettingsMiscBinding
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class SettingsMiscFragment : BaseFragment<SettingsMiscViewModel>(R.layout.fragment_settings_misc) {

  override val viewModel by viewModels<SettingsMiscViewModel>()
  private val binding by viewBinding(FragmentSettingsMiscBinding::bind)

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()
    launchAndRepeatStarted(
      { viewModel.uiState.collect { render(it) } },
      { viewModel.messageFlow.collect { showSnack(it) } },
      doAfterLaunch = { viewModel.loadSettings() },
    )
  }

  private fun setupView() {
    binding.settingsDeleteCache.onClick {
      viewModel.deleteImagesCache(requireAppContext())
    }
  }

  @SuppressLint("SetTextI18n")
  private fun render(uiState: SettingsMiscUiState) {
    uiState.run {
      with(binding) {
        userId.let { settingsUserId.text = it }
        settingsVersion.text = "Showboxd v${BuildConfig.VER_NAME} (${BuildConfig.VER_CODE})"
      }
    }
  }
}
