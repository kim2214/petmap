package com.kimdev.petmap.ui.settings

import com.kimdev.petmap.ui.theme.primaryText
import androidx.compose.foundation.layout.heightIn
import android.app.Activity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.AdUnits
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Update
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kimdev.petmap.BuildConfig
import com.kimdev.petmap.R
import com.kimdev.petmap.ui.components.PetWeightDialog
import com.kimdev.petmap.ui.components.formatPetWeight
import com.kimdev.petmap.core.ads.AdsConsent
import com.kimdev.petmap.core.common.Constants
import com.kimdev.petmap.core.util.openUrl
import com.kimdev.petmap.core.util.sendEmail
import com.kimdev.petmap.data.local.DirectionsApp
import com.kimdev.petmap.data.local.FontScale
import com.kimdev.petmap.data.local.ThemeMode
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** 테마 모드 표시 라벨 (data enum → UI 문자열). */
@get:StringRes
private val ThemeMode.labelRes: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    }

/** 글자 크기 표시 라벨. */
@get:StringRes
private val DirectionsApp.labelRes: Int
    get() = when (this) {
        DirectionsApp.NAVER -> R.string.directions_app_naver
        DirectionsApp.KAKAO -> R.string.directions_app_kakao
    }

private val FontScale.labelRes: Int
    get() = when (this) {
        FontScale.NORMAL -> R.string.font_scale_normal
        FontScale.LARGE -> R.string.font_scale_large
        FontScale.EXTRA_LARGE -> R.string.font_scale_extra_large
    }

private const val PRIVACY_POLICY_URL =
    "https://kim2214.github.io/privacy-policy.html"
private const val CONTACT_EMAIL = Constants.CONTACT_EMAIL

@Composable
fun SettingsScreen(
    onOpenLicenses: () -> Unit,
    onReplayOnboarding: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    var showThemeDialog by rememberSaveable { mutableStateOf(false) }
    val petWeightKg by viewModel.petWeightKg.collectAsStateWithLifecycle()
    var showPetWeightDialog by rememberSaveable { mutableStateOf(false) }
    val fontScale by viewModel.fontScale.collectAsStateWithLifecycle()
    var showFontScaleDialog by rememberSaveable { mutableStateOf(false) }
    val directionsApp by viewModel.directionsApp.collectAsStateWithLifecycle()
    var showDirectionsDialog by rememberSaveable { mutableStateOf(false) }
    val dataInfo by viewModel.dataInfo.collectAsStateWithLifecycle()
    val dataInfoFailed by viewModel.dataInfoFailed.collectAsStateWithLifecycle()
    val dataUpdate by viewModel.dataUpdate.collectAsStateWithLifecycle()
    // EEA 등에서만 true. 이 경우 동의를 다시 변경할 진입점 제공이 Google 정책상 필수다.
    val adPrivacyRequired by AdsConsent.privacyOptionsRequired.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            stringResource(R.string.nav_settings),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .padding(start = 20.dp, top = 24.dp, bottom = 8.dp)
                .semantics { heading() },
        )

        SectionTitle(stringResource(R.string.settings_section_pet))
        SettingsCard {
            SettingRow(
                Icons.Filled.Pets,
                stringResource(R.string.pet_weight_title),
                subtitle = petWeightKg?.let { stringResource(R.string.pet_weight_value_format, formatPetWeight(it)) }
                    ?: stringResource(R.string.pet_weight_desc),
            ) { showPetWeightDialog = true }
        }

        SectionTitle(stringResource(R.string.settings_section_screen))
        SettingsCard {
            SettingRow(
                Icons.Filled.DarkMode,
                stringResource(R.string.settings_theme),
                subtitle = stringResource(themeMode.labelRes),
            ) { showThemeDialog = true }
            SettingRow(
                Icons.Filled.FormatSize,
                stringResource(R.string.settings_font_scale),
                subtitle = stringResource(fontScale.labelRes),
            ) { showFontScaleDialog = true }
            SettingRow(
                Icons.Filled.Replay,
                stringResource(R.string.settings_replay_onboarding),
                subtitle = stringResource(R.string.settings_replay_onboarding_desc),
                onClick = onReplayOnboarding,
            )
        }

        SectionTitle(stringResource(R.string.settings_section_apps))
        SettingsCard {
            SettingRow(
                Icons.Filled.Directions,
                stringResource(R.string.settings_directions_app),
                subtitle = stringResource(directionsApp.labelRes),
            ) { showDirectionsDialog = true }
        }

        SectionTitle(stringResource(R.string.settings_section_terms))
        SettingsCard {
            SettingRow(Icons.Filled.Policy, stringResource(R.string.settings_privacy)) { context.openUrl(PRIVACY_POLICY_URL) }
            if (adPrivacyRequired) {
                SettingRow(
                    Icons.Filled.AdUnits,
                    stringResource(R.string.settings_ad_privacy),
                    subtitle = stringResource(R.string.settings_ad_privacy_desc),
                ) {
                    // UMP 폼은 Activity 위에 표시된다
                    (context as? Activity)?.let { AdsConsent.showPrivacyOptions(it) }
                }
            }
            SettingRow(Icons.AutoMirrored.Filled.Article, stringResource(R.string.settings_licenses), onClick = onOpenLicenses)
        }

        SectionTitle(stringResource(R.string.settings_section_contact))
        val emailSubject = stringResource(R.string.settings_email_subject)
        val reportSubject = stringResource(R.string.report_place_subject)
        val reportBody = stringResource(R.string.report_place_body_format, "")
        SettingsCard {
            SettingRow(
                Icons.Filled.AddLocationAlt,
                stringResource(R.string.settings_report_place),
                subtitle = stringResource(R.string.settings_report_place_desc),
            ) { context.sendEmail(CONTACT_EMAIL, subject = reportSubject, body = reportBody) }
            SettingRow(Icons.Filled.Email, stringResource(R.string.settings_email), subtitle = CONTACT_EMAIL) {
                context.sendEmail(CONTACT_EMAIL, subject = emailSubject)
            }
        }

        SectionTitle(stringResource(R.string.settings_section_data_source))
        SettingsCard {
            SettingRow(
                Icons.Filled.Storage,
                stringResource(R.string.settings_data_source),
                subtitle = stringResource(R.string.settings_data_source_desc),
            )
            SettingRow(
                Icons.Filled.Update,
                stringResource(R.string.settings_data_updated),
                subtitle = dataInfo?.let { info ->
                    val count = "%,d".format(Locale.KOREA, info.placeCount)
                    val date = info.dataDate?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.KOREA))
                    if (date != null) stringResource(R.string.settings_data_updated_format, date, count)
                    else stringResource(R.string.settings_data_count_format, count)
                } ?: stringResource(
                    if (dataInfoFailed) R.string.settings_data_updated_failed else R.string.settings_data_updated_loading,
                ),
            )
            SettingRow(
                Icons.Filled.CloudDownload,
                stringResource(R.string.settings_data_check),
                subtitle = stringResource(
                    when (dataUpdate) {
                        DataUpdateUiState.Idle -> R.string.settings_data_check_desc
                        DataUpdateUiState.Checking -> R.string.settings_data_check_running
                        DataUpdateUiState.UpToDate -> R.string.settings_data_check_latest
                        DataUpdateUiState.Updated -> R.string.settings_data_check_updated
                        DataUpdateUiState.Failed -> R.string.settings_data_check_failed
                    },
                ),
                onClick = viewModel::checkDataUpdate,
                // 눌러도 화면이 바뀌지 않고 이 줄의 설명만 "확인 중 → 최신이에요"로 바뀐다 → 스크린 리더에 알린다
                announceChanges = true,
            )
        }

        SectionTitle(stringResource(R.string.settings_section_app_info))
        SettingsCard {
            SettingRow(
                Icons.Filled.Info,
                stringResource(R.string.settings_version),
                subtitle = stringResource(R.string.settings_version_format, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            )
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showPetWeightDialog) {
        PetWeightDialog(
            current = petWeightKg,
            onSave = { kg ->
                viewModel.setPetWeight(kg)
                showPetWeightDialog = false
            },
            onDismiss = { showPetWeightDialog = false },
            onClear = {
                viewModel.setPetWeight(null)
                showPetWeightDialog = false
            },
        )
    }

    if (showThemeDialog) {
        RadioDialog(
            title = stringResource(R.string.settings_theme),
            options = ThemeMode.entries,
            current = themeMode,
            labelOf = { stringResource(it.labelRes) },
            onSelect = {
                viewModel.setThemeMode(it)
                showThemeDialog = false
            },
            onDismiss = { showThemeDialog = false },
        )
    }
    if (showDirectionsDialog) {
        RadioDialog(
            title = stringResource(R.string.settings_directions_app),
            options = DirectionsApp.entries,
            current = directionsApp,
            labelOf = { stringResource(it.labelRes) },
            onSelect = {
                viewModel.setDirectionsApp(it)
                showDirectionsDialog = false
            },
            onDismiss = { showDirectionsDialog = false },
        )
    }
    if (showFontScaleDialog) {
        RadioDialog(
            title = stringResource(R.string.settings_font_scale),
            options = FontScale.entries,
            current = fontScale,
            labelOf = { stringResource(it.labelRes) },
            onSelect = {
                viewModel.setFontScale(it)
                showFontScaleDialog = false
            },
            onDismiss = { showFontScaleDialog = false },
        )
    }
}

/** 라디오 선택 다이얼로그 (테마·글자 크기 공용). 선택 즉시 적용되고 닫힌다. */
@Composable
private fun <T> RadioDialog(
    title: String,
    options: List<T>,
    current: T,
    labelOf: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                // selectable + null onClick: 행과 라디오가 별개 타깃으로 두 번 읽히지 않게
                // 하나의 라디오버튼 시맨틱으로 병합한다.
                options.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = option == current,
                                role = Role.RadioButton,
                                onClick = { onSelect(option) },
                            )
                            // 라디오 24dp + 여백으로는 40dp 라 터치 타깃 48dp 에 못 미친다
                            .heightIn(min = 48.dp)
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option == current, onClick = null)
                        Text(labelOf(option), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        // 선택 즉시 적용·닫힘이라 확인 버튼이 없다. 닫기는 바깥 탭/뒤로가기로 충분.
        confirmButton = {},
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primaryText,
        modifier = Modifier
            .padding(start = 20.dp, top = 20.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

/** 섹션별 설정 묶음 카드. 목록의 PlaceCard 와 같은 흰 카드 + 20dp 라운드 시각 언어. */
@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp), content = content)
    }
}

/** [announceChanges]: 설명([subtitle])이 제자리에서 바뀌는 줄 — 바뀔 때마다 스크린 리더가 읽는다 */
@Composable
internal fun SettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    announceChanges: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button) { onClick() } else Modifier)
            .then(if (announceChanges) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onClick != null) {
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
