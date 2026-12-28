package com.jasonkuo.dailyrecorder

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
            val playerState by vm.player.state.collectAsStateWithLifecycle()
            LaunchedEffect(orientation) {
                applyOrientation(orientation)
            }
            LaunchedEffect(playerState.volumeControlStream) {
                volumeControlStream = playerState.volumeControlStream
            }
            DailyRecorderTheme(themeMode = themeMode) { AppRoot(vm) }
        }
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
