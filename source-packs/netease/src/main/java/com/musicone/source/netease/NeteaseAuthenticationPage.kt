package com.musicone.source.netease

import androidx.compose.runtime.*
import com.musicone.source.sdk.*
import kotlinx.coroutines.*

/** 登录页：扫码和短信登录，登录成功后通知宿主退出登录页。 */
internal class NeteaseAuthenticationPage(private val session: NeteaseSession,
    private val authentication: NeteaseSourceAuthentication,
    private val onLoginCompleted: () -> Unit) : SourceAuthenticationPage {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var login by mutableStateOf(NeteaseLoginState())
    private var challenge by mutableStateOf<SourceAuthChallenge?>(null)
    private var qrJob: Job? = null
    private var resendJob: Job? = null
    private var requestJob: Job? = null
    private var revision = 0L
    private var closed = false

    fun cancel() {
        revision++
        qrJob?.cancel(); requestJob?.cancel(); resendJob?.cancel()
        challenge = null
        authentication.cancel()
        // 离开页面即作废旧二维码：保留旧状态会让下次进入停在无人轮询的过时二维码上
        login = login.resetSms().copy(qrStatus = NeteaseQrLoginStatus.IDLE, qrUrl = "", qrMessage = null)
    }

    fun back(): Boolean {
        val wasWeb = challenge?.kind == "web"
        cancel()
        return wasWeb
    }

    private fun launch(block: suspend () -> Unit): Job = scope.launch {
        try { block() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { if (!closed) login = login.copy(message = error.message ?: "网易云请求失败，请重试", working = false) }
    }

    private fun beginQr() {
        cancel()
        login = login.copy(qrStatus = NeteaseQrLoginStatus.LOADING, qrMessage = null)
        qrJob = launch {
            try {
                val created = authentication.begin("qr", emptyMap()); challenge = created
                if (created.kind == "web") return@launch
                login = login.copy(qrUrl = created.displayUrl.orEmpty(), qrStatus = NeteaseQrLoginStatus.WAITING_SCAN, qrMessage = created.message)
                while (currentCoroutineContext().isActive) {
                    delay(1_500)
                    val result = authentication.continueAuthentication(requireNotNull(challenge), emptyMap())
                    if (result.challenge != null) challenge = result.challenge
                    when (result.progress) {
                        SourceAuthProgress.SUCCEEDED -> { complete(); return@launch }
                        SourceAuthProgress.EXPIRED -> { login = login.copy(qrStatus = NeteaseQrLoginStatus.EXPIRED, qrMessage = result.message); return@launch }
                        SourceAuthProgress.VERIFICATION_REQUIRED -> return@launch
                        else -> login = login.copy(qrStatus = if (result.progress == SourceAuthProgress.CONFIRMATION_REQUIRED)
                            NeteaseQrLoginStatus.WAITING_CONFIRM else NeteaseQrLoginStatus.WAITING_SCAN, qrMessage = result.message)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { login = login.copy(qrStatus = NeteaseQrLoginStatus.FAILED, qrMessage = error.message) }
        }
    }

    private fun request(block: suspend () -> Unit) {
        if (login.working) return
        val expected = ++revision
        login = login.copy(working = true, message = null)
        requestJob = launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (revision == expected) login = login.copy(message = error.message ?: "网易云请求失败，请重试")
            } finally { if (revision == expected) login = login.copy(working = false) }
        }
    }

    private fun sendCode() = request {
        val created = authentication.begin("sms", mapOf("phone" to login.phone, "countryCode" to login.countryCode))
        currentCoroutineContext().ensureActive()
        challenge = created
        login = login.copy(captchaSent = challenge?.kind == "sms", message = challenge?.message, resendSeconds = 60)
        resendJob?.cancel(); resendJob = scope.launch { while (login.resendSeconds > 0) { delay(1000); login = login.copy(resendSeconds = (login.resendSeconds - 1).coerceAtLeast(0)) } }
    }

    private fun submit(input: Map<String, String>) = request {
        val result = authentication.continueAuthentication(requireNotNull(challenge) { "请先获取验证码" }, input)
        currentCoroutineContext().ensureActive()
        if (result.challenge != null) challenge = result.challenge
        if (result.progress == SourceAuthProgress.SUCCEEDED) complete() else login = login.copy(message = result.message)
    }

    private fun complete() {
        challenge = null
        login = login.resetSms().copy(qrStatus = NeteaseQrLoginStatus.SUCCESS)
        onLoginCompleted()
    }

    @Composable override fun Content() {
        DisposableEffect(this) { onDispose { cancel() } }
        if (challenge?.kind == "web") {
            NeteaseOfficialLoginContent(login.working, login.message, onCancel = { back() }, onComplete = { submit(mapOf("cookie" to it.cookie)) })
        } else NeteaseLoginScreen(login, NeteaseLoginActions(
            onBack = { cancel(); onLoginCompleted() }, onStartQrLogin = ::beginQr,
            onStopQrLogin = { qrJob?.cancel(); if (challenge?.kind == "qr") authentication.cancel() },
            onSelectLoginMethod = { method ->
                if (method != login.loginMethod) {
                    cancel(); login = login.copy(loginMethod = method)
                }
            },
            onCountryCodeChange = {
                val updated = login.changeCountry(it)
                if (updated != login) { cancel(); login = updated }
            }, onPhoneChange = {
                val updated = login.changePhone(it)
                if (updated != login) { cancel(); login = updated }
            },
            onCaptchaChange = { login = login.copy(captcha = it.filter(Char::isDigit).take(10), message = null) },
            onSendCaptcha = { sendCode() }, onLogin = { submit(mapOf("code" to login.captcha)) }))
    }

    fun close() {
        closed = true
        cancel()
        scope.cancel()
    }
}