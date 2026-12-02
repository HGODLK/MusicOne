package com.musicone.source.kugou

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.musicone.source.sdk.*
import com.musicone.source.loginui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val KUGOU_QR_FAST_POLL_WINDOW_MS = 60_000L
internal const val KUGOU_QR_FAST_POLL_INTERVAL_MS = 1_000L
internal const val KUGOU_QR_SLOW_POLL_INTERVAL_MS = 4_000L
internal const val KUGOU_QR_EXPIRE_TIMEOUT_MS = 300_000L
internal const val KUGOU_QR_MAX_POLL_ERRORS = 3

/** 前 60 秒每 1 秒轮询提升扫码响应，之后降频到每 4 秒降低风控压力。 */
internal fun kugouQrPollDelayMs(elapsedMs: Long): Long =
    if (elapsedMs < KUGOU_QR_FAST_POLL_WINDOW_MS) KUGOU_QR_FAST_POLL_INTERVAL_MS else KUGOU_QR_SLOW_POLL_INTERVAL_MS

internal class KugouSourceAuthenticationPage(private val state: () -> KugouPackageState,
    private val authentication: KugouSourceAuthentication, private val onAccountChanged: () -> Unit) : SourceAuthenticationPage {
    private var backAction: (() -> Boolean)? = null
    fun onBack(): Boolean = backAction?.invoke() == true

    @Composable override fun Content() {
        val owner = state()
        val scope = rememberCoroutineScope()
        var account by remember(owner) { mutableStateOf(authentication.currentAccount()) }
        var expiredNotice by remember(owner) {
            mutableStateOf(if (owner.isExpired()) owner.expiredReason() ?: "酷狗音乐登录状态已失效，请重新登录" else null)
        }
        var method by remember { mutableStateOf("qr") }
        var country by remember { mutableStateOf("86") }
        var phone by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        var challenge by remember { mutableStateOf<SourceAuthChallenge?>(null) }
        var lastQrUrl by remember { mutableStateOf<String?>(null) }
        var qrVisualState by remember { mutableStateOf(PlatformQrLoginStatus.WAITING_SCAN) }
        var message by remember { mutableStateOf<String?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var resendSeconds by remember { mutableIntStateOf(0) }
        fun cancelPending() { authentication.cancel(); challenge = null; code = ""; resendSeconds = 0 }
        fun update(result: SourceAuthResult) {
            message = result.message
            when (result.progress) {
                SourceAuthProgress.SUCCEEDED -> {
                    account = authentication.currentAccount()
                    expiredNotice = null
                    challenge = null
                    lastQrUrl = null
                    qrVisualState = PlatformQrLoginStatus.WAITING_SCAN
                    code = ""
                    resendSeconds = 0
                    onAccountChanged()
                }
                SourceAuthProgress.CONFIRMATION_REQUIRED -> {
                    qrVisualState = PlatformQrLoginStatus.WAITING_CONFIRM
                    challenge = result.challenge
                }
                SourceAuthProgress.EXPIRED -> {
                    qrVisualState = PlatformQrLoginStatus.EXPIRED
                    challenge = null
                }
                else -> {
                    qrVisualState = PlatformQrLoginStatus.WAITING_SCAN
                    challenge = result.challenge
                }
            }
        }
        fun launchAction(block: suspend () -> Unit) {
            scope.launch {
                busy = true; error = null
                try { block() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.asUserMessage() }
                finally { busy = false }
            }
        }
        fun startQr() {
            launchAction {
                cancelPending()
                message = null
                qrVisualState = PlatformQrLoginStatus.WAITING_SCAN
                val next = authentication.begin("qr", emptyMap())
                challenge = next
                lastQrUrl = next.displayUrl
                message = next.message
            }
        }
        // 监听底层会话状态变更，保证后台核验标为过期后登录页能实时显示失效提示。
        DisposableEffect(owner) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key?.startsWith("session_kugou_") == true) {
                    account = authentication.currentAccount()
                    expiredNotice = if (owner.isExpired()) {
                        owner.expiredReason() ?: "酷狗音乐登录状态已失效，请重新登录"
                    } else null
                }
            }
            owner.preferences.registerOnSharedPreferenceChangeListener(listener)
            val task = owner.environment.host.registerTask { scope.cancel() }
            onDispose {
                owner.preferences.unregisterOnSharedPreferenceChangeListener(listener)
                task.close()
                authentication.cancel()
                backAction = null
            }
        }
        // 切到扫码登录或会话失效时自动拉取新二维码
        LaunchedEffect(method, account.status) {
            if (method == "qr" && account.status != SourceSessionStatus.AUTHENTICATED && challenge == null) startQr()
        }
        SideEffect { backAction = {
            if (challenge?.kind == "verification") { cancelPending(); true } else false
        } }
        val current = challenge
        LaunchedEffect(current?.id) {
            if (current?.kind == "qr") {
                val startedAt = SystemClock.elapsedRealtime()
                var consecutiveErrors = 0
                try {
                    while (true) {
                        val elapsed = SystemClock.elapsedRealtime() - startedAt
                        if (elapsed >= KUGOU_QR_EXPIRE_TIMEOUT_MS) {
                            qrVisualState = PlatformQrLoginStatus.EXPIRED
                            message = "二维码已过期，请点击刷新"
                            challenge = null
                            break
                        }
                        delay(kugouQrPollDelayMs(elapsed))
                        val result = try {
                            authentication.continueAuthentication(current, emptyMap()).also {
                                consecutiveErrors = 0
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            consecutiveErrors += 1
                            if (consecutiveErrors <= KUGOU_QR_MAX_POLL_ERRORS) {
                                message = "网络波动，正在重试扫码状态..."
                                continue
                            }
                            throw failure
                        }
                        update(result)
                        if (result.progress in setOf(SourceAuthProgress.SUCCEEDED, SourceAuthProgress.EXPIRED)) break
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.asUserMessage(); challenge = null }
            } else if (current?.kind == "sms") {
                for (remaining in 60 downTo 0) { resendSeconds = remaining; if (remaining > 0) delay(1000) }
            }
        }
        val activeQrUrl = challenge?.takeIf { it.kind == "qr" }?.displayUrl ?: lastQrUrl
        val effectiveError = error ?: expiredNotice?.takeIf { account.status == SourceSessionStatus.EXPIRED }
        Box(Modifier.fillMaxSize()) {
            SourceLoginScreen(
                title = "酷狗音乐账号", accent = Color(KUGOU_PAGE_COLOR),
                state = SourceLoginContentState(method, busy, activeQrUrl,
                    account.status == SourceSessionStatus.AUTHENTICATED, message, effectiveError, country, phone, code,
                    resendSeconds, challenge?.kind == "sms" && code.isNotBlank()),
                reduceMotion = owner.environment.host.reduceMotion,
                onSelectMethod = { selected ->
                    if (selected != method) {
                        cancelPending(); method = selected; error = null; message = null
                    }
                },
                accountContent = {
                    SourceLoginAccount(account, busy,
                        onRefresh = {
                            launchAction {
                                account = authentication.refreshAccount()
                                if (account.status == SourceSessionStatus.EXPIRED) {
                                    expiredNotice = owner.expiredReason() ?: "酷狗音乐登录状态已失效，请重新登录"
                                    message = null
                                    onAccountChanged()
                                } else {
                                    expiredNotice = null
                                    message = "账号信息已刷新"
                                    onAccountChanged()
                                }
                            }
                        },
                        onLogout = { launchAction {
                            cancelPending(); authentication.logout(); account = authentication.currentAccount(); onAccountChanged()
                            expiredNotice = null
                            lastQrUrl = null
                            qrVisualState = PlatformQrLoginStatus.WAITING_SCAN
                            message = "已退出登录"
                        } })
                },
            ) { displayed, interactive ->
                if (displayed.method == "qr") {
                    val url = displayed.qrUrl
                    SourceLoginQrPanel("酷狗音乐", displayed.busy, !url.isNullOrBlank(),
                        displayed.signedIn, displayed.message, displayed.error, ::startQr, interactive) {
                        if (!url.isNullOrBlank()) {
                            val image = remember(url) { qrImage(url) }
                            Box(Modifier.fillMaxSize()) {
                                Image(image.asImageBitmap(), "酷狗音乐登录二维码", Modifier.fillMaxSize())
                                when (qrVisualState) {
                                    PlatformQrLoginStatus.WAITING_CONFIRM -> QrStatusOverlay(
                                        text = "已扫码\n请在手机端确认登录",
                                        clickable = false,
                                        onClick = {},
                                    )
                                    PlatformQrLoginStatus.EXPIRED -> QrStatusOverlay(
                                        text = "二维码已过期\n点击刷新",
                                        clickable = interactive && !displayed.busy,
                                        onClick = ::startQr,
                                    )
                                    else -> Unit
                                }
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        SourceLoginSmsForm(displayed.country, displayed.phone, displayed.code, displayed.busy, displayed.resendSeconds,
                            canLogin = displayed.canLogin, interactive = interactive,
                            onCountryChange = { country = it; cancelPending(); message = null; error = null },
                            onPhoneChange = { phone = it; cancelPending(); message = null; error = null },
                            onCodeChange = { code = it },
                            onSend = { launchAction {
                                challenge = authentication.begin("sms", mapOf("countryCode" to country, "phone" to phone))
                                message = challenge?.message
                            } },
                            onLogin = {
                                val active = challenge
                                if (active?.kind == "sms") launchAction {
                                    update(authentication.continueAuthentication(active, mapOf("code" to code)))
                                }
                            })
                        SourceLoginFeedback(displayed.message, displayed.error)
                    }
                }
            }
            challenge?.takeIf { it.kind == "verification" }?.let { active ->
                authentication.security(active)?.let { verification ->
                    KugouSecurityVerificationScreen(verification, busy, error,
                        onCancel = { cancelPending(); message = "已取消安全验证" },
                        onComplete = { proof -> launchAction { update(authentication.continueAuthentication(active, authentication.proofInput(proof))) } })
                }
            }
        }
    }

    @Composable
    private fun QrStatusOverlay(text: String, clickable: Boolean, onClick: () -> Unit) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.68f))
                .let { if (clickable) it.clickable(onClick = onClick) else it }
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }

    private fun qrImage(url: String): Bitmap {
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 480, 480, mapOf(EncodeHintType.MARGIN to 1))
        val pixels = IntArray(matrix.width * matrix.height) { index -> if (matrix[index % matrix.width, index / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
        return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    }
}

