package com.musicone.source.qq.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 扫码登录控制器：取消或刷新二维码后自动丢弃旧轮询的迟到结果。 */
internal class QqQrLoginController(
    private val scope: CoroutineScope,
    private val create: suspend (MusicSource, PlatformLoginMethod, String) -> PlatformQrChallenge,
    private val check: suspend (PlatformQrChallenge) -> PlatformQrResult,
    private val onChanged: (PlatformQrLoginStatus, String?, PlatformQrChallenge?) -> Unit,
    private val onSuccess: suspend (String, MusicAccount) -> Unit,
    private val onSecurity: (Throwable, Boolean) -> Boolean,
    private val onStop: (PlatformQrChallenge) -> Unit = {},
    private val pollIntervalMs: Long = 2_000L,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private var job: Job? = null
    private var generation = 0L
    private var pending: PlatformQrChallenge? = null
    private var deadline = 0L

    fun start(source: MusicSource, method: PlatformLoginMethod, deviceId: String, verificationCredential: String = "") {
        stop()
        val ticket = generation
        onChanged(PlatformQrLoginStatus.LOADING, null, null)
        job = scope.launch {
            val challenge = try {
                create(source, method, deviceId).copy(verificationCredential = verificationCredential)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                if (generation == ticket && !onSecurity(error, false)) {
                    onChanged(PlatformQrLoginStatus.FAILED, error.message ?: "扫码登录失败，请重试", null)
                }
                return@launch
            }
            currentCoroutineContext().ensureActive()
            if (generation != ticket) return@launch
            pending = challenge
            val lifetimeMs = challenge.expiresInSeconds.coerceAtLeast(30L) * 1_000L
            deadline = nowMillis() + lifetimeMs
            onChanged(PlatformQrLoginStatus.WAITING_SCAN, challenge.scanMessage.ifBlank { "请使用${source.label} App 扫码" }, challenge)
            poll(ticket)
        }
    }

    fun stop() {
        generation++
        val previous = pending
        pending = null
        job?.cancel()
        job = null
        previous?.let(onStop)
    }

    fun mergeVerificationCredential(credential: String) {
        pending = pending?.let { it.copy(credentialSeed = mergePlatformCredentials(it.credentialSeed, credential)) }
    }

    fun restartAfterVerification(credential: String): Boolean {
        val challenge = pending ?: return false
        start(challenge.source, challenge.loginMethod, challenge.deviceId,
            mergePlatformCredentials(challenge.verificationCredential, credential))
        return true
    }

    fun resume() {
        if (pending == null) return
        job?.cancel()
        val ticket = ++generation
        job = scope.launch { poll(ticket) }
    }

    private suspend fun poll(ticket: Long) {
        var scanned = false
        var scannedMessage: String? = null
        while (generation == ticket) {
            delay(pollIntervalMs)
            val challenge = pending ?: return
            if (nowMillis() >= deadline) {
                onStop(challenge)
                onChanged(PlatformQrLoginStatus.EXPIRED, "二维码已过期，请点击刷新", null)
                pending = null
                return
            }
            val result = try {
                check(challenge)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                if (generation == ticket && !onSecurity(error, true)) {
                    onStop(challenge)
                    onChanged(PlatformQrLoginStatus.FAILED, error.message ?: "扫码登录失败，请重试", null)
                }
                return
            }
            currentCoroutineContext().ensureActive()
            if (generation != ticket) return
            // 长轮询或 MQTT 单轮等待超时不会撤销此前已扫码的提示。
            val status = if (scanned && result.status == PlatformQrLoginStatus.WAITING_SCAN) {
                PlatformQrLoginStatus.WAITING_CONFIRM
            } else result.status
            if (result.status == PlatformQrLoginStatus.WAITING_CONFIRM && result.message.isNotBlank()) {
                scannedMessage = result.message
            }
            val message = if (status != result.status) {
                scannedMessage ?: "已扫码，请在手机上确认登录"
            } else result.message
            scanned = scanned || status == PlatformQrLoginStatus.WAITING_CONFIRM
            pending = challenge.copy(credentialSeed = result.credential)
            onChanged(status, message, pending)
            when (status) {
                PlatformQrLoginStatus.EXPIRED, PlatformQrLoginStatus.FAILED -> {
                    onStop(challenge)
                    pending = null
                    return
                }
                PlatformQrLoginStatus.SUCCESS -> {
                    onStop(challenge)
                    pending = null
                    val account = result.account
                    if (account == null || result.credential.isBlank() || account.source != challenge.source) {
                        onChanged(PlatformQrLoginStatus.FAILED, "平台未返回完整登录结果，请重新生成二维码", null)
                    } else {
                        try {
                            onSuccess(result.credential, account)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            currentCoroutineContext().ensureActive()
                            if (generation == ticket && !onSecurity(error, true))
                                onChanged(PlatformQrLoginStatus.FAILED, error.message ?: "登录结果保存失败，请重试", null)
                        }
                    }
                    return
                }
                else -> Unit
            }
        }
    }
}
