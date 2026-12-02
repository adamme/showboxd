package com.michaldrabik.ui_settings.sections.trakt

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.michaldrabik.ui_base.R as BaseR
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import androidx.work.WorkInfo.State
import androidx.work.WorkManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.data_remote.trakt.auth.TraktPkceProvider
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.OnTraktAuthorizeListener
import com.michaldrabik.ui_base.trakt.TraktSyncWorker
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.events.MessageEvent
import com.michaldrabik.ui_base.utilities.extensions.gone
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.openWebUrl
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.TraktSyncSchedule.OFF
import com.michaldrabik.ui_settings.R
import com.michaldrabik.ui_settings.databinding.FragmentSettingsTraktBinding
import com.michaldrabik.ui_settings.sections.trakt.SettingsTraktUiEvent.RequestNotificationsPermission
import com.michaldrabik.ui_settings.sections.trakt.SettingsTraktUiEvent.RequiresScrob2fa
import com.michaldrabik.ui_settings.sections.trakt.SettingsTraktUiEvent.StartAuthorization
import com.michaldrabik.ui_settings.sections.trakt.views.TraktNotificationsRationaleView
import dagger.hilt.android.AndroidEntryPoint
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@AndroidEntryPoint
class SettingsTraktFragment :
  BaseFragment<SettingsTraktViewModel>(R.layout.fragment_settings_trakt),
  OnTraktAuthorizeListener {

  override val viewModel by viewModels<SettingsTraktViewModel>()
  private val binding by viewBinding(FragmentSettingsTraktBinding::bind)

  @Inject lateinit var pkceProvider: TraktPkceProvider

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()
    setupWorkManager()
    launchAndRepeatStarted(
      { viewModel.uiState.collect { render(it) } },
      { viewModel.eventFlow.collect { handleEvent(it) } },
      { viewModel.messageFlow.collect { showSnack(it) } },
      doAfterLaunch = { viewModel.loadSettings() },
    )
  }

  private fun setupView() {
    with(binding) {
      settingsTraktQuickRemove.onClick {
        viewModel.enableQuickRemove(!settingsTraktQuickRemoveSwitch.isChecked)
      }
      settingsTraktSync.onClick {
        navigateTo(R.id.actionSettingsFragmentToTraktSync)
      }
      settingsScrobSyncNow.onClick {
        viewModel.syncScrobNow()
      }
    }
  }

  private fun setupWorkManager() {
    WorkManager
      .getInstance(requireAppContext())
      .getWorkInfosByTagLiveData(TraktSyncWorker.TAG_ID)
      .observe(viewLifecycleOwner) {
        binding.settingsTraktSyncProgress.visibleIf(it.any { work -> work.state == State.RUNNING })
      }
  }

  @SuppressLint("SetTextI18n")
  private fun render(uiState: SettingsTraktUiState) {
    uiState.run {
      with(binding) {
        // Scrob section
        settingsScrobProgress.visibleIf(isSigningInScrob)
        settingsScrobCheckIcon.visibleIf(isSignedInScrob && !isSigningInScrob)
        settingsScrobSyncNow.visibleIf(isSignedInScrob)
        settingsScrobSyncSchedule.visibleIf(isSignedInScrob)
        settingsScrobSyncProgress.visibleIf(isSyncingScrob)

        settingsScrobAccountSummary.text = if (isSignedInScrob) {
          "Connected to $scrobServerUrl as $scrobDisplayName · Tap to configure or sign out"
        } else if (scrobServerUrl.isNotBlank()) {
          "$scrobServerUrl · Tap to sign in"
        } else {
          getString(R.string.textSettingsScrobAccountNotConnected)
        }

        settingsScrobSyncNowSummary.text = if (scrobLastSyncAt > 0L) {
          "Last synced: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(scrobLastSyncAt))}"
        } else {
          getString(R.string.textSettingsScrobSyncNowSummary)
        }

        settingsScrobSyncScheduleSummary.text = when (scrobSyncSchedule) {
          "MINUTES_15" -> "Every 15 minutes"
          "HOURS_1" -> "Every hour"
          "HOURS_6" -> "Every 6 hours"
          "HOURS_12" -> "Every 12 hours"
          "DAYS_1" -> "Daily"
          "DAYS_7" -> "Weekly"
          else -> "Off"
        }

        val keysSummary = buildList {
          add("OMDb ${if (omdbApiKey.isNotBlank()) "✓" else "—"}")
          add("TMDB ${if (tmdbApiKey.isNotBlank()) "✓" else "—"}")
          add("Trakt ${if (traktClientId.isNotBlank()) "✓" else "—"}")
        }.joinToString(" · ")
        settingsApiKeysSummary.text = keysSummary

        settingsScrobAccount.onClick {
          if (isSignedInScrob) showScrobAccountOptionsDialog(uiState) else showScrobLoginDialog(uiState)
        }
        settingsScrobSyncSchedule.onClick { showScrobScheduleDialog(scrobSyncSchedule) }
        settingsApiKeys.onClick { showApiKeysDialog(uiState) }

        // Optional Trakt.tv section
        settingsTraktAuthorizeProgress.visibleIf(isSigningIn)
        settingsTraktSync.visibleIf(isSignedInTrakt)
        settingsTraktQuickSync.visibleIf(isSignedInTrakt)
        settingsTraktQuickRemove.visibleIf(isSignedInTrakt)
        settingsTraktQuickRate.visibleIf(isSignedInTrakt)
        settingsTraktIcon.gone()
        settingsTraktAuthorizeIcon.visibleIf(isSignedInTrakt)

        settingsTraktQuickRateSwitch.isChecked = settings?.traktQuickRateEnabled ?: false
        settingsTraktQuickRate.alpha = 1F
        settingsTraktQuickRateTitle.setCompoundDrawables(null, null, null, null)
        settingsTraktQuickRate.onClick {
          viewModel.enableQuickRate(!settingsTraktQuickRateSwitch.isChecked)
        }

        settingsTraktQuickRemoveSwitch.isChecked = settings?.traktQuickRemoveEnabled ?: false
        settingsTraktQuickRemove.onClick {
          viewModel.enableQuickRemove(!settingsTraktQuickRemoveSwitch.isChecked)
        }

        settingsTraktQuickSyncSwitch.isChecked = settings?.traktQuickSyncEnabled ?: false
        settingsTraktQuickSync.onClick {
          val isChecked = settingsTraktQuickSyncSwitch.isChecked
          viewModel.enableQuickSync(!isChecked)
          if (!isChecked && settings?.traktSyncSchedule != OFF) {
            showQuickSyncConfirmationDialog()
          }
        }

        settingsTraktAuthorize.onClick {
          if (isSignedInTrakt) {
            showLogoutDialog()
          } else if (!isSigningIn) {
            viewModel.startAuthorization(requireAppContext())
          }
        }

        settingsTraktAuthorizeSummary.text = when {
          isSignedInTrakt -> when {
            traktUsername.isNotEmpty() -> getString(
              R.string.textSettingsTraktAuthorizeSummarySignOutUser,
              traktUsername,
            )
            else -> getString(R.string.textSettingsTraktAuthorizeSummarySignOut)
          }
          else -> getString(R.string.textSettingsTraktAuthorizeSummarySignIn)
        }
      }
    }
  }

  private fun showScrobAccountOptionsDialog(uiState: SettingsTraktUiState) {
    MaterialAlertDialogBuilder(requireContext(), R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_dialog))
      .setTitle("Scrob Server")
      .setMessage("Signed in to ${uiState.scrobServerUrl} as ${uiState.scrobDisplayName}.")
      .setPositiveButton("Edit / Re-Login") { _, _ -> showScrobLoginDialog(uiState) }
      .setNegativeButton("Sign Out") { _, _ -> viewModel.logoutScrob() }
      .setNeutralButton(R.string.textCancel, null)
      .show()
  }

  private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

  private fun styledDialogEditText(
    ctx: Context,
    hintText: String,
    initialValue: String = "",
    inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT,
    initialVisibility: Int = View.VISIBLE,
  ): EditText =
    EditText(ctx).apply {
      hint = hintText
      if (initialValue.isNotEmpty()) setText(initialValue)
      inputType = inputTypeFlags
      visibility = initialVisibility
      background = ContextCompat.getDrawable(ctx, BaseR.drawable.bg_showboxd_dialog_input)
      setTextColor(0xFFFFFFFF.toInt())
      setHintTextColor(0xFF9CA3AF.toInt())
      textSize = 14f
      setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ).apply {
        bottomMargin = 8.dp()
      }
    }

  private fun showScrobLoginDialog(uiState: SettingsTraktUiState) {
    val ctx = requireContext()
    val container = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(20.dp(), 12.dp(), 20.dp(), 4.dp())
    }

    val urlInput = styledDialogEditText(
      ctx,
      hintText = "Server URL (https://scrob.example.com)",
      initialValue = uiState.scrobServerUrl,
      inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
    )
    val userInput = styledDialogEditText(
      ctx,
      hintText = "Username or Email",
      inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
    )
    val passInput = styledDialogEditText(
      ctx,
      hintText = "Password",
      inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
    )
    val apiKeyInput = styledDialogEditText(
      ctx,
      hintText = "Scrob API Key (optional instead of login)",
      inputTypeFlags = InputType.TYPE_CLASS_TEXT,
      initialVisibility = View.GONE,
    )
    val useApiKeyCheck = CheckBox(ctx).apply {
      text = "Sign in with API Key instead"
      setTextColor(0xFFE5E7EB.toInt())
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ).apply {
        bottomMargin = 6.dp()
      }
      setOnCheckedChangeListener { _, checked ->
        userInput.visibility = if (checked) View.GONE else View.VISIBLE
        passInput.visibility = if (checked) View.GONE else View.VISIBLE
        apiKeyInput.visibility = if (checked) View.VISIBLE else View.GONE
      }
    }

    val cfIdInput = styledDialogEditText(
      ctx,
      hintText = "CF-Access-Client-Id (optional)",
      initialValue = uiState.scrobCfId,
      initialVisibility = if (uiState.scrobCfId.isNotBlank()) View.VISIBLE else View.GONE,
    )
    val cfSecretInput = styledDialogEditText(
      ctx,
      hintText = "CF-Access-Client-Secret (optional)",
      initialValue = uiState.scrobCfSecret,
      inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
      initialVisibility = if (uiState.scrobCfSecret.isNotBlank()) View.VISIBLE else View.GONE,
    )
    val cfToggle = CheckBox(ctx).apply {
      text = "Cloudflare Access headers (optional)"
      setTextColor(0xFFE5E7EB.toInt())
      isChecked = uiState.scrobCfId.isNotBlank() || uiState.scrobCfSecret.isNotBlank()
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ).apply {
        bottomMargin = 6.dp()
      }
      setOnCheckedChangeListener { _, checked ->
        val vis = if (checked) View.VISIBLE else View.GONE
        cfIdInput.visibility = vis
        cfSecretInput.visibility = vis
      }
    }

    listOf(urlInput, useApiKeyCheck, userInput, passInput, apiKeyInput, cfToggle, cfIdInput, cfSecretInput)
      .forEach { container.addView(it) }

    MaterialAlertDialogBuilder(ctx, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(ctx, R.drawable.bg_dialog))
      .setTitle("Connect Scrob Server")
      .setView(container)
      .setPositiveButton("Sign In") { _, _ ->
        val url = urlInput.text.toString().trim()
        val cfId = cfIdInput.text.toString().trim()
        val cfSecret = cfSecretInput.text.toString().trim()
        if (useApiKeyCheck.isChecked) {
          viewModel.signInScrobWithApiKey(url, apiKeyInput.text.toString().trim(), cfId, cfSecret)
        } else {
          viewModel.signInScrobWithPassword(
            url,
            userInput.text.toString().trim(),
            passInput.text.toString(),
            cfId,
            cfSecret,
          )
        }
      }
      .setNegativeButton(R.string.textCancel, null)
      .show()
  }

  private fun show2faPromptDialog(tempToken: String) {
    val ctx = requireContext()
    val container = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(20.dp(), 12.dp(), 20.dp(), 4.dp())
    }
    val info = TextView(ctx).apply {
      text = "Enter your 6-digit authenticator code:"
      setTextColor(0xFFE5E7EB.toInt())
      setPadding(0, 0, 0, 8.dp())
    }
    val codeInput = styledDialogEditText(
      ctx,
      hintText = "123456",
      inputTypeFlags = InputType.TYPE_CLASS_NUMBER,
    )
    container.addView(info)
    container.addView(codeInput)

    MaterialAlertDialogBuilder(ctx, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(ctx, R.drawable.bg_dialog))
      .setTitle("Two-Factor Authentication")
      .setView(container)
      .setPositiveButton("Verify") { _, _ ->
        viewModel.verifyScrob2fa(tempToken, codeInput.text.toString().trim())
      }
      .setNegativeButton(R.string.textCancel, null)
      .show()
  }

  private fun showScrobScheduleDialog(current: String) {
    val keys = arrayOf("OFF", "MINUTES_15", "HOURS_1", "HOURS_6", "HOURS_12", "DAYS_1", "DAYS_7")
    val labels = arrayOf("Off", "Every 15 minutes", "Every hour", "Every 6 hours", "Every 12 hours", "Daily", "Weekly")
    val selected = keys.indexOf(current).coerceAtLeast(0)
    MaterialAlertDialogBuilder(requireContext(), R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_dialog))
      .setTitle("Scrob Auto-Sync Schedule")
      .setSingleChoiceItems(labels, selected) { dialog, idx ->
        viewModel.setScrobSyncSchedule(keys[idx])
        dialog.dismiss()
      }
      .show()
  }

  private fun showApiKeysDialog(uiState: SettingsTraktUiState) {
    val ctx = requireContext()
    val container = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(20.dp(), 12.dp(), 20.dp(), 4.dp())
    }
    val omdbInput = styledDialogEditText(
      ctx,
      hintText = "OMDb API Key (recommended for scores & search)",
      initialValue = uiState.omdbApiKey,
    )
    val tmdbInput = styledDialogEditText(
      ctx,
      hintText = "TMDB Read Access Token (optional)",
      initialValue = uiState.tmdbApiKey,
    )
    val traktInput = styledDialogEditText(
      ctx,
      hintText = "Trakt Client ID (optional)",
      initialValue = uiState.traktClientId,
    )
    container.addView(omdbInput)
    container.addView(tmdbInput)
    container.addView(traktInput)

    MaterialAlertDialogBuilder(ctx, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(ctx, R.drawable.bg_dialog))
      .setTitle(R.string.textSettingsApiKeysTitle)
      .setView(container)
      .setPositiveButton("Save") { _, _ ->
        viewModel.saveApiKeys(
          omdbInput.text.toString().trim(),
          tmdbInput.text.toString().trim(),
          traktInput.text.toString().trim(),
        )
      }
      .setNegativeButton(R.string.textCancel, null)
      .show()
  }

  private fun handleEvent(event: Event<*>) {
    when (event) {
      StartAuthorization -> openTraktAuthWebsite()
      RequestNotificationsPermission -> showNotificationsRationaleDialog()
      is RequiresScrob2fa -> show2faPromptDialog(event.tempToken)
    }
  }

  private fun showQuickSyncConfirmationDialog() {
    MaterialAlertDialogBuilder(requireContext(), R.style.AlertDialog)
      .setTitle(R.string.textSettingsQuickSyncConfirmationTitle)
      .setMessage(R.string.textSettingsQuickSyncConfirmationMessage)
      .setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_dialog))
      .setPositiveButton(R.string.textTurnOff) { _, _ ->
        viewModel.setTraktSyncSchedule(OFF)
      }.setNegativeButton(R.string.textNotNow) { _, _ -> }
      .show()
  }

  private fun showLogoutDialog() {
    MaterialAlertDialogBuilder(requireContext(), R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_dialog))
      .setTitle(R.string.textSettingsLogoutTitle)
      .setMessage(R.string.textSettingsLogoutMessage)
      .setPositiveButton(R.string.textYes) { _, _ ->
        viewModel.logoutTrakt()
      }.setNegativeButton(R.string.textCancel) { _, _ -> }
      .show()
  }

  @SuppressLint("InlinedApi")
  private fun showNotificationsRationaleDialog() {
    val context = requireContext()
    val view = TraktNotificationsRationaleView(context)
    MaterialAlertDialogBuilder(context, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, R.drawable.bg_dialog))
      .setView(view)
      .setPositiveButton(R.string.textYes) { _, _ ->
        requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }.setNegativeButton(R.string.textNo) { _, _ -> openTraktAuthWebsite() }
      .show()
  }

  private fun openTraktAuthWebsite() {
    openWebUrl(pkceProvider.createAuthorizeUrl()) ?: showSnack(MessageEvent.Error(R.string.errorCouldNotFindApp))
  }

  override fun onAuthorizationResult(authData: Uri?) {
    viewModel.authorizeTrakt(authData)
  }

  private val requestPermissionLauncher =
    registerForActivityResult(RequestPermission()) { _ ->
      openTraktAuthWebsite()
    }
}
