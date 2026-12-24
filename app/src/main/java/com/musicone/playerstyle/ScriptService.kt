package com.musicone.playerstyle

import android.app.Service
import android.content.*
import android.os.*
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

internal object ScriptVm {
    init { System.loadLibrary("mscs") }
    external fun start(source: ByteArray): Long
    external fun step(handle: Long, input: ByteArray): ByteArray?
    external fun errorLine(): Int
    external fun stop(handle: Long)
}

/** 只在独立的隔离进程内编译和运行。每次绑定创建独立会话，销毁后不复用脚本全局状态。 */
class ScriptService : Service() {
    private val lock = Any()
    private var machine = 0L
    private val watchdog = Handler(Looper.getMainLooper())
    private var owner: IBinder? = null

    private fun clear() {
        if (machine != 0L) ScriptVm.stop(machine)
        machine = 0L
        owner = null
    }

    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in 1..3 || reply == null) return super.onTransact(code, data, reply, flags)
            val token = data.readStrongBinder() ?: return false
            synchronized(lock) {
                val active = AtomicBoolean(true)
                // 原生库调用或编译无法响应解释器中断时，只终止脚本进程。
                val alarm = Runnable { if (active.get()) android.os.Process.killProcess(android.os.Process.myPid()) }
                watchdog.postDelayed(alarm, if (code == 1) 2000L else 250L)
                try {
                    if (code == 1) {
                        val source = data.createByteArray() ?: return false
                        if (source.size !in 1..(SCRIPT_LIMIT + 4096)) return false
                        clear()
                        machine = ScriptVm.start(source)
                        if (machine == 0L) { reply.writeInt(ScriptVm.errorLine()); return true }
                        reply.writeInt(-1)
                        owner = token
                    } else {
                        if (token !== owner || machine == 0L) return false
                        if (code == 3) clear() else {
                            val bytes = data.createByteArray() ?: return false
                            if (bytes.size > 96 * 1024) return false
                            val result = ScriptVm.step(machine, bytes)
                            if (result == null) { reply.writeInt(ScriptVm.errorLine()); clear(); return true }
                            reply.writeInt(-1)
                            reply.writeByteArray(result)
                        }
                    }
                    return true
                } finally {
                    active.set(false)
                    watchdog.removeCallbacks(alarm)
                }
            }
        }
    }
    override fun onBind(intent: Intent): IBinder = endpoint
    override fun onDestroy() {
        synchronized(lock) { clear() }
        super.onDestroy()
    }
}

internal class ScriptLink(private val app: Context) : ServiceConnection {
    private val ready = CompletableDeferred<IBinder>()
    private val token = Binder()
    private var bound = false
    override fun onServiceConnected(name: ComponentName, service: IBinder) { ready.complete(service) }
    override fun onServiceDisconnected(name: ComponentName) { ready.cancel() }
    override fun onBindingDied(name: ComponentName) { ready.cancel() }
    override fun onNullBinding(name: ComponentName) { ready.cancel() }

    suspend fun open(source: ByteArray) {
        bound = app.bindService(Intent(app, ScriptService::class.java), this, Context.BIND_AUTO_CREATE)
        check(bound)
        withTimeout(5000) { send(1, source) }
    }
    suspend fun step(input: String) = send(2, input.encodeToByteArray()).decodeToString(throwOnInvalidSequence = true)

    private suspend fun send(code: Int, bytes: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        val remote = ready.await()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeStrongBinder(token)
            data.writeByteArray(bytes)
            check(remote.transact(code, data, reply, 0))
            if (code != 3) {
                val line = reply.readInt()
                if (line >= 0) throw ScriptExecutionFailure(code == 1, line)
            }
            if (code == 2) requireNotNull(reply.createByteArray()).also { check(it.size <= 32768) } else byteArrayOf()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
    suspend fun close() = withContext(NonCancellable) {
        if (bound) {
            if (ready.isCompleted) runCatching { send(3, byteArrayOf()) }
            app.unbindService(this@ScriptLink)
        }
    }
}

internal class ScriptExecutionFailure(val opening: Boolean, val line: Int) : Exception()
