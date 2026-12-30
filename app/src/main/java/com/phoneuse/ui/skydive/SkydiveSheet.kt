package com.phoneuse.ui.skydive

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.R
import com.phoneuse.i18n.tr
import com.phoneuse.service.PhoneUseAccessibilityService
import com.phoneuse.skydive.SkydiveRuntime
import com.phoneuse.skydive.SkydiveTile
import com.phoneuse.ui.theme.BodyText
import com.phoneuse.ui.theme.Buddy
import com.phoneuse.ui.theme.BuddyTone
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.SheetGrip
import com.phoneuse.ui.theme.SheetShape
import com.phoneuse.ui.theme.pu

/**
 * Floating orb sheet for Gemini Live Mode — reuses the existing orb UI and connects directly to
 * the main chat relay (Tier 0 Local -> Tier 1 Gemini Decisions -> Tier 2 Gemini 3.5 Flash-Lite).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkydiveSheet(microphone: Boolean, onMicrophone: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val c = pu
    val activity = LocalActivity.current ?: return
    val connected by PhoneUseAccessibilityService.connected.collectAsState()
    val busy by SkydiveRuntime.chatRunner.running.collectAsState()
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        onMicrophone(SkydiveRuntime.hasMicrophone(activity))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = SheetShape,
        containerColor = c.surface,
        scrimColor = c.scrim,
        dragHandle = { SheetGrip() },
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Buddy(72.dp, tone = BuddyTone.SKY)
                Column(Modifier.padding(start = 16.dp)) {
                    Text(
                        tr("Live Orb (Gemini)", "라이브 오브 (Gemini)"),
                        Modifier.semantics { heading() },
                        fontSize = 24.sp, lineHeight = 32.sp, letterSpacing = (-0.5).sp, fontWeight = FontWeight.Bold, color = c.text,
                    )
                    BodyText(
                        tr(
                            "Floats over other apps and relays voice or typed commands straight into your Gemini chat.",
                            "다른 앱 위에 떠서 음성이나 글 명령을 Gemini 채팅으로 바로 전달해요.",
                        ),
                        color = c.textSub,
                    )
                }
            }

            if (!connected) {
                PuButton(
                    tr("Turn on Accessibility", "접근성 서비스 켜기"),
                    onClick = { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    Modifier.fillMaxWidth(),
                    kind = ButtonKind.PRIMARY,
                )
                BodyText(
                    tr(
                        "Android 13–15 sideload note: if Accessibility is restricted, tap App Info → ⋮ → Allow restricted settings.",
                        "사이드로드 안내: 접근성이 제한되면 앱 정보 → ⋮ → 제한된 설정 허용을 눌러 주세요.",
                    ),
                    color = c.textSub,
                )
                PuButton(
                    tr("Open App Info", "앱 정보 열기"),
                    onClick = {
                        activity.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")),
                        )
                    },
                    Modifier.fillMaxWidth(),
                    kind = ButtonKind.OUTLINE,
                )
            }

            if (!microphone) {
                PuButton(
                    tr("Allow Microphone", "마이크 허용"),
                    onClick = {
                        val perms = buildList {
                            add(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        permissions.launch(perms.toTypedArray())
                    },
                    Modifier.fillMaxWidth(),
                    kind = ButtonKind.OUTLINE,
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PuButton(
                    tr("Add Quick Settings Tile", "빠른 설정 타일 추가"),
                    onClick = {
                        activity.getSystemService(StatusBarManager::class.java).requestAddTileService(
                            ComponentName(activity, SkydiveTile::class.java),
                            "Live Orb",
                            Icon.createWithResource(activity, R.drawable.ic_stat_phoneuse),
                            activity.mainExecutor,
                        ) {}
                    },
                    Modifier.fillMaxWidth(),
                    kind = ButtonKind.OUTLINE,
                )
            }

            PuButton(
                if (busy) tr("Close Orb", "오브 닫기") else tr("Launch Floating Orb", "플로팅 오브 띄우기"),
                onClick = {
                    if (SkydiveRuntime.open.value) SkydiveRuntime.close() else SkydiveRuntime.open(activity)
                    onDismiss()
                },
                Modifier.fillMaxWidth(),
                kind = ButtonKind.PRIMARY,
                enabled = connected,
            )
        }
    }
}
