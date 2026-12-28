package com.jasonkuo.dailyrecorder

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.jasonkuo.dailyrecorder.audio.AudioPlayer
import com.jasonkuo.dailyrecorder.data.AppOrientation
import com.jasonkuo.dailyrecorder.data.AppSettings
import com.jasonkuo.dailyrecorder.data.LocaleHelper
import com.jasonkuo.dailyrecorder.ui.AllRecordingsScreen
import com.jasonkuo.dailyrecorder.ui.AppViewModel
import com.jasonkuo.dailyrecorder.ui.ConcatScreen
import com.jasonkuo.dailyrecorder.ui.DayScreen
import com.jasonkuo.dailyrecorder.ui.HomeScreen
import com.jasonkuo.dailyrecorder.ui.LanTransferScreen
import com.jasonkuo.dailyrecorder.ui.TrimScreen
import com.jasonkuo.dailyrecorder.ui.theme.DailyRecorderTheme
import java.io.File
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyOrientation(AppSettings.currentOrientation(this))
        enableEdgeToEdge()
        setContent {
            val vm: AppViewModel = viewModel()
            val themeMode by vm.themeMode.collectAsStateWithLifecycle()
            val orientation by vm.orientation.collectAsStateWithLifecycle()
            LaunchedEffect(orientation) {
                applyOrientation(orientation)
            }
            DailyRecorderTheme(themeMode = themeMode) { AppRoot(vm) }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if ((event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            AudioPlayer.dispatchHardwareVolumeKey(event.keyCode, event.action)
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun applyOrientation(mode: AppOrientation) {
        val target = when (mode) {
            AppOrientation.AUTO -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            AppOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            AppOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (requestedOrientation != target) {
            requestedOrientation = target
        }
    }
}

@Composable
private fun AppRoot(vm: AppViewModel) {
    val nav = rememberNavController()

    NavHost(navController = nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                vm = vm,
                onOpenDay = { day -> nav.navigate("day/$day") },
                onOpenAll = { nav.navigate("all") },
                onOpenTransfer = { nav.navigate("transfer") },
            )
        }
        composable("all") {
            AllRecordingsScreen(
                vm = vm,
                onBack = { nav.popBackStack() },
                onTrim = { rec -> nav.navigate("trim?path=${Uri.encode(rec.path)}") },
                onConcat = { nav.navigate("concat") },
                onSendToDevice = { nav.navigate("transfer") },
            )
        }
        composable(
            "day/{date}",
            arguments = listOf(navArgument("date") { type = NavType.StringType }),
        ) { entry ->
            val day = LocalDate.parse(entry.arguments?.getString("date") ?: LocalDate.now().toString())
            DayScreen(
                vm = vm,
                day = day,
                onBack = { nav.popBackStack() },
                onTrim = { rec -> nav.navigate("trim?path=${Uri.encode(rec.path)}") },
                onConcat = { nav.navigate("concat?day=$day") },
                onSendToDevice = { nav.navigate("transfer") },
            )
        }
        composable("transfer") {
            LanTransferScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable(
            "trim?path={path}",
            arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
        ) { entry ->
            val path = entry.arguments?.getString("path").orEmpty()
            TrimScreen(vm = vm, file = File(path), onBack = { nav.popBackStack() })
        }
        composable(
            "concat?day={day}",
            arguments = listOf(navArgument("day") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }),
        ) { entry ->
            val day = entry.arguments?.getString("day")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ConcatScreen(vm = vm, initialDay = day, onBack = { nav.popBackStack() })
        }
    }

    val playerState by vm.player.state.collectAsStateWithLifecycle()
    playerState.speakerVolumeOverlayPct?.let { pct ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (pct <= 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.playback_speaker_volume_fmt, pct),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                    )
                    Spacer(Modifier.width(10.dp))
                    LinearProgressIndicator(
                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.width(72.dp),
                        color = MaterialTheme.colorScheme.inversePrimary,
                        trackColor = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.25f),
                    )
                }
            }
        }
    }

    val busy by vm.busy.collectAsStateWithLifecycle()
    busy?.let { msg ->
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        ) {
            Card {
                Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Spacer(Modifier.width(20.dp))
                    Text(msg)
                }
            }
        }
    }
}
