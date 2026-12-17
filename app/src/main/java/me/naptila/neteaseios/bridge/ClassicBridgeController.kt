package me.naptila.neteaseios.bridge

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.naptila.neteaseios.proxy.MpayProxyService
import me.naptila.neteaseios.ui.BridgeUiState
import me.naptila.neteaseios.ui.StatusTone

internal class ClassicBridgeController(
    private val activity: ComponentActivity,
    private val scope: CoroutineScope,
    private val readState: () -> BridgeUiState,
    private val updateState: ((BridgeUiState) -> BridgeUiState) -> Unit,
    private val refreshFromPrefs: (Boolean) -> Unit,
    private val showMessage: (String, StatusTone) -> Unit,
    private val launchDirectoryPickerIntent: (Intent) -> Unit,
) {
    private var session: MpayBridgeSession? = null
    private var classicOverlay: ClassicPrepareOverlay? = null
    private var directorySpec: GameSpec? = null
    private var resumePrepareAfterGrant: Boolean = false

    val hasActiveSession: Boolean
        get() = session != null

    fun restoreInstanceState(savedInstanceState: Bundle?) {
        savedInstanceState?.getString(KEY_DIR_PACKAGE)?.let { pkg ->
            if (BridgeProtocol.isValidPackageName(pkg)) {
                directorySpec = GameSpec(pkg, savedInstanceState.getString(KEY_DIR_NAME) ?: pkg)
                resumePrepareAfterGrant = savedInstanceState.getBoolean(KEY_DIR_RESUME, false)
                updateState { it.copy(busy = true) }
            }
        }
    }

    fun saveInstanceState(outState: Bundle) {
        directorySpec?.let {
            outState.putString(KEY_DIR_PACKAGE, it.packageName)
            outState.putString(KEY_DIR_NAME, it.displayName)
            outState.putBoolean(KEY_DIR_RESUME, resumePrepareAfterGrant)
        }
    }

    fun hideOverlay() {
        classicOverlay?.hide()
    }

    fun onConfigurationChanged() {
        classicOverlay?.onScreenMetricsChanged()
    }

    fun destroy() {
        classicOverlay?.hide()
        classicOverlay = null
        session?.close()
        session = null
    }

    fun onDirectoryPickerResult(result: ActivityResult) {
        val spec = directorySpec
        val shouldResumePrepare = resumePrepareAfterGrant
        directorySpec = null
        resumePrepareAfterGrant = false

        val uri = result.data?.data
        if (spec == null || result.resultCode != Activity.RESULT_OK || uri == null) {
            if (shouldResumePrepare) {
                complete("未授权目录，本次准备已取消。", StatusTone.Warning)
            } else {
                complete("已取消目录授权。", StatusTone.Neutral)
            }
            return
        }

        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SeedStorage.saveDirectoryGrant(
                        context = activity,
                        packageName = spec.packageName,
                        uri = uri,
                        flags = result.data?.flags ?: 0,
                    )
                }
                updateState { it.copy(busy = false) }
                refreshFromPrefs(false)

                if (shouldResumePrepare) {
                    if (readState().currentGame?.spec?.packageName == spec.packageName) {
                        beginPrepare()
                    } else {
                        showMessage("已保存目录授权，请重新选择目标游戏。", StatusTone.Warning)
                    }
                } else {
                    showMessage("已保存「${spec.displayName}」目录授权。", StatusTone.Success)
                }
            } catch (e: Exception) {
                val msg = if (e is SeedStorageException) {
                    e.message.orEmpty().ifBlank { "目录授权失败，请重试。" }
                } else {
                    "目录授权失败，请重试。"
                }
                complete(msg, StatusTone.Warning)
            }
        }
    }

    fun selectTransportMode(mode: SeedTransportMode) {
        val state = readState()
        if (state.busy) return
        val pkg = state.currentGame?.spec?.packageName
        if (pkg != null) {
            SeedStorage.setTransportMode(activity, pkg, mode)
            val granted = SeedStorage.hasValidDirectoryGrant(activity, pkg)
            updateState { it.copy(transportMode = mode, safAuthorized = granted) }
        } else {
            updateState { it.copy(transportMode = mode) }
        }
    }

    fun toggleNonEmptyToken(enabled: Boolean) {
        val state = readState()
        if (state.busy) return
        val pkg = state.currentGame?.spec?.packageName
        if (pkg != null) {
            SeedStorage.setNonEmptyTokenEnabled(activity, pkg, enabled)
        }
        updateState { it.copy(nonEmptyToken = enabled) }
    }

    fun toggleRememberAccount(enabled: Boolean) {
        val state = readState()
        if (state.busy) return
        val pkg = state.currentGame?.spec?.packageName
        if (pkg != null) {
            SeedStorage.setRememberAccountEnabled(activity, pkg, enabled)
        }
        updateState { it.copy(rememberAccount = enabled) }
    }

    fun authorizeCurrentGameDirectory() {
        val state = readState()
        if (state.busy) return
        val spec = state.currentGame?.spec ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }
        launchDirectoryPicker(spec, resumePrepare = false)
    }

    fun beginPrepare() {
        val state = readState()
        if (state.busy) return
        val spec = state.currentGame?.spec ?: run {
            showMessage("请先选择目标游戏。", StatusTone.Warning)
            return
        }

        val selectedMode = state.transportMode
        val useNonEmptyToken = state.nonEmptyToken
        val useRememberAccount = state.rememberAccount
        updateState {
            it.copy(
                busy = true,
                statusMessage = "正在连接「${spec.displayName}」准备 iOS 登录…",
                statusTone = StatusTone.Neutral,
            )
        }

        Thread({
            try {
                val target = GameTarget.verify(activity, spec)
                val next = MpayBridgeSession(
                    context = activity,
                    target = target,
                    transportMode = selectedMode,
                    nonEmptyToken = useNonEmptyToken,
                    rememberAccount = useRememberAccount,
                    listener = object : MpayBridgeSession.Listener {
                        override fun onSubmitted(gameId: String, confirmed: Boolean, usedSaf: Boolean) {
                            val text = if (confirmed) {
                                "准备完成，回「${target.appLabel}」点「切换账号」重登即可。"
                            } else {
                                "请求已发送（无独立回调），回「${target.appLabel}」点「切换账号」重登核对即可。"
                            }
                            complete(
                                text = text,
                                tone = if (confirmed) StatusTone.Success else StatusTone.Warning,
                            )
                        }

                        override fun onFailed(message: String) {
                            complete(text = message, tone = StatusTone.Error)
                        }
                    },
                )
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) {
                        next.close()
                        return@runOnUiThread
                    }
                    session?.close()
                    session = next
                    refreshFromPrefs(false)
                    if (MpayProxyService.isOverlayEnabled(activity) && MpayProxyService.hasOverlayPermission(activity)) {
                        val overlay = classicOverlay ?: ClassicPrepareOverlay(activity) {
                            complete("已取消本次 iOS 登录准备。", StatusTone.Neutral)
                        }.also { classicOverlay = it }
                        overlay.show("准备 iOS 中…")
                    }
                    next.start()
                }
            } catch (_: PackageManager.NameNotFoundException) {
                activity.runOnUiThread { complete("未找到已安装的「${spec.displayName}」。", StatusTone.Error) }
            } catch (_: DirectoryAccessRequired) {
                activity.runOnUiThread {
                    launchDirectoryPicker(spec, resumePrepare = true)
                }
            } catch (e: SeedStorageException) {
                activity.runOnUiThread {
                    complete(e.message ?: "准备文件通道不可用。", StatusTone.Error)
                }
            } catch (_: IllegalStateException) {
                activity.runOnUiThread {
                    complete("「${spec.displayName}」不支持此登录方式。", StatusTone.Warning)
                }
            } catch (_: Exception) {
                activity.runOnUiThread {
                    complete("准备失败，请检查目录授权或剩余空间后重试。", StatusTone.Error)
                }
            }
        }, "NeteaseBridgeSetup").apply {
            isDaemon = true
            start()
        }
    }

    private fun launchDirectoryPicker(spec: GameSpec, resumePrepare: Boolean) {
        if (activity.isFinishing || activity.isDestroyed) return
        session?.close()
        session = null
        directorySpec = spec
        resumePrepareAfterGrant = resumePrepare
        updateState { it.copy(busy = true) }
        showMessage("请选择内部存储 Android/media（或 ${spec.packageName}）目录。", StatusTone.Warning)
        try {
            launchDirectoryPickerIntent(SeedStorage.directoryIntent())
        } catch (_: Exception) {
            directorySpec = null
            resumePrepareAfterGrant = false
            complete("系统目录选择器不可用。", StatusTone.Error)
        }
    }

    private fun complete(text: String, tone: StatusTone) {
        classicOverlay?.hide()
        session?.close()
        session = null
        updateState { it.copy(busy = false) }
        refreshFromPrefs(false)
        showMessage(text, tone)
    }

    companion object {
        private const val KEY_DIR_PACKAGE = "directory_package"
        private const val KEY_DIR_NAME = "directory_name"
        private const val KEY_DIR_RESUME = "directory_resume_prepare"
    }
}
