package io.github.NotWayOut.MIUINavBar.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.NotWayOut.MIUINavBar.BuildConfig
import io.github.NotWayOut.MIUINavBar.R
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val MAINTAINER_URL = "https://github.com/Ru1n9527"
private const val REPO_URL = "$MAINTAINER_URL/HyperNavBar"
private const val FORK_SOURCE_URL = "https://github.com/NotWayOut/MIUINavBar-by-MIUI-Extra"

/**
 * 关于模块页：展示模块信息、上游署名及参考项目。
 */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val uriHandler = LocalUriHandler.current

    SettingsScaffold(title = stringResource(R.string.about_title), onBack = onBack) {
        item(key = "module") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(R.string.app_name), style = MiuixTheme.textStyles.title3)
                    Text(
                        text = stringResource(R.string.module_version, BuildConfig.VERSION_NAME),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Text(
                        text = stringResource(R.string.about_description),
                        style = MiuixTheme.textStyles.body2,
                    )
                }
            }
        }
        item(key = "developers") {
            SettingsGroup(stringResource(R.string.about_section_developers)) {
                BasicComponent(
                    title = "Ruin",
                    summary = stringResource(R.string.about_dev_maintainer_summary, "@Ru1n9527"),
                    startAction = { AvatarImage(R.drawable.avatar_ruin) },
                    onClick = { openUrl(uriHandler, MAINTAINER_URL) },
                )
                SettingsDivider()
                BasicComponent(
                    title = "NotWayOut",
                    summary = stringResource(R.string.about_dev_fork_summary),
                    startAction = { AvatarImage(R.drawable.avatar_notwayout) },
                    onClick = { openUrl(uriHandler, FORK_SOURCE_URL) },
                )
                SettingsDivider()
                BasicComponent(
                    title = "Art-Chen",
                    summary = stringResource(R.string.about_dev_original_summary),
                    startAction = { AvatarImage(R.drawable.avatar_artchen) },
                    onClick = { openUrl(uriHandler, "https://github.com/Art-Chen/MIUI-Extra-YukiAPI") },
                )
            }
        }
        item(key = "links") {
            SettingsGroup(stringResource(R.string.about_section_others)) {
                AboutLinkRow(
                    title = stringResource(R.string.about_source),
                    summary = stringResource(R.string.about_source_detail),
                    uriHandler = uriHandler,
                    url = "$REPO_URL/tree/api102",
                )
                SettingsDivider()
                AboutLinkRow(
                    title = stringResource(R.string.about_releases),
                    summary = stringResource(R.string.about_releases_detail),
                    uriHandler = uriHandler,
                    url = "$REPO_URL/releases",
                )
                SettingsDivider()
                AboutLinkRow(
                    title = stringResource(R.string.about_license),
                    summary = stringResource(R.string.about_license_detail),
                    uriHandler = uriHandler,
                    url = "$REPO_URL/blob/api102/LICENSE",
                )
            }
        }
        item(key = "references") {
            SettingsGroup(stringResource(R.string.about_section_references)) {
                AboutLinkRow(
                    title = "MIUI-Extra-YukiAPI",
                    summary = stringResource(R.string.about_ref_upstream),
                    uriHandler = uriHandler,
                    url = "https://github.com/Art-Chen/MIUI-Extra-YukiAPI",
                )
                SettingsDivider()
                AboutLinkRow(
                    title = "libxposed",
                    summary = stringResource(R.string.about_ref_libxposed),
                    uriHandler = uriHandler,
                    url = "https://github.com/libxposed",
                )
                SettingsDivider()
                AboutLinkRow(
                    title = "miuix",
                    summary = stringResource(R.string.about_ref_miuix),
                    uriHandler = uriHandler,
                    url = "https://github.com/compose-miuix-ui/miuix",
                )
                SettingsDivider()
                AboutLinkRow(
                    title = "YukiHookAPI",
                    summary = stringResource(R.string.about_ref_yukihook),
                    uriHandler = uriHandler,
                    url = "https://github.com/HighCapable/YukiHookAPI",
                )
                SettingsDivider()
                AboutLinkRow(
                    title = "XiaomiHelper",
                    summary = stringResource(R.string.about_ref_xiaomihelper),
                    uriHandler = uriHandler,
                    url = "https://github.com/HowieHChen/XiaomiHelper",
                )
            }
        }
        item {
            Text(
                text = stringResource(R.string.about_copyright),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun AboutLinkRow(
    title: String,
    summary: String,
    uriHandler: UriHandler,
    url: String,
) {
    ArrowPreference(
        title = title,
        summary = summary,
        onClick = { openUrl(uriHandler, url) },
    )
}

@Composable
private fun AvatarImage(resId: Int) {
    Image(
        painter = painterResource(resId),
        contentDescription = null,
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape),
        contentScale = ContentScale.Crop,
    )
}

private fun openUrl(uriHandler: UriHandler, url: String) {
    try {
        uriHandler.openUri(url)
    } catch (_: IllegalArgumentException) {
        // No external URI handler is installed.
    }
}
