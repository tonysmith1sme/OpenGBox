package com.tony.opengbox.core.engine.gms.proxy

import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.engine.trace.*

/**
 * 完整性回包的**协议形状**注册表。
 *
 * 背景：Play Integrity 的请求是 `FLAG_ONEWAY`，结果通过请求里带的一个 callback binder 异步回传。
 * 真机实测拿到的只是一个 752 字节的 parcel + 一个本地强引用 binder，**AIDL 定义不公开**，
 * 所以这里把"可能的回包形态"列成一张表，按优先级依次尝试，并逐个记录结果：
 * 一旦某个 shape 成功（`transact` 返回 true 且对方没抛 `RemoteException`），就认为命中。
 *
 * 这是纯逻辑部分（可 JVM 单测）；真正写 parcel 的部分在 [IntegrityCallbackEmitter]。
 */
enum class CallbackShape(val shapeId: String) {
    /** `onIntegrityTokenResponse(Bundle)`：最常见。 */
    BUNDLE("bundle"),

    /** parcelable 带类名的写法：`int 1 + 类名 + Bundle`。 */
    PARCELABLE_NAME("parcelable"),

    /** 只有一个字符串 token。 */
    TOKEN_STRING("token"),

    /** 只回错误码。 */
    ERROR_ONLY("error"),

    /** 空快照（GBox 对 Play 商店 DroidGuard 的处理：`new byte[0]`）。 */
    EMPTY_BYTES("empty"),
    ;

    companion object {
        fun from(id: String?): CallbackShape? = entries.firstOrNull { it.shapeId == id }
    }
}

object CallbackProtocol {

    const val INTEGRITY_CALLBACK_SUFFIX = "Callback"
    const val SAFETYNET_CALLBACK = "com.google.android.gms.safetynet.internal.ISafetyNetCallbacks"

    /**
     * 按 callback 的描述符（`IBinder.getInterfaceDescriptor()`，本地 binder 一定能读到）
     * 决定尝试顺序。
     */
    fun shapesFor(descriptor: String?): List<CallbackShape> {
        val d = descriptor?.lowercase().orEmpty()
        return when {
            d.contains("integrity") -> listOf(
                CallbackShape.BUNDLE,
                CallbackShape.PARCELABLE_NAME,
                CallbackShape.TOKEN_STRING,
                CallbackShape.ERROR_ONLY,
            )

            d.contains("safetynet") -> listOf(
                CallbackShape.BUNDLE,
                CallbackShape.ERROR_ONLY,
            )

            d.contains("droidguard") -> listOf(
                CallbackShape.EMPTY_BYTES,
                CallbackShape.BUNDLE,
            )

            // 描述符读不到时：先试最通用的 Bundle，再试只有 token 的写法
            else -> listOf(
                CallbackShape.BUNDLE,
                CallbackShape.TOKEN_STRING,
                CallbackShape.ERROR_ONLY,
            )
        }
    }

    /** transact code：Integrity/SafetyNet 的回调都是单方法接口，两种候选都试。 */
    fun codesFor(shape: CallbackShape): List<Int> = when (shape) {
        CallbackShape.BUNDLE, CallbackShape.PARCELABLE_NAME, CallbackShape.TOKEN_STRING -> listOf(1, 2)
        CallbackShape.ERROR_ONLY -> listOf(1, 2)
        CallbackShape.EMPTY_BYTES -> listOf(1, 2)
    }

    /**
     * 从请求 parcel 的候选字符串里挑 nonce。
     *
     * Play Integrity 的 nonce 一定是 base64 且长度 ≥ 16；拿不到就返回空串（不影响回包，
     * 只是让本地桩 token 里带的信息少一点）。
     */
    fun guessNonce(candidates: List<String>): String =
        candidates.firstOrNull { it.length >= 16 && it.all { c -> c.isLetterOrDigit() || c == '+' || c == '/' || c == '=' } }
            ?: ""
}

/**
 * 回调注入器（真机上执行）。
 *
 * 调用点：`IntegrityStubBinder.onTransact` 收到 ONE_WAY 请求后，找到 callback binder 交给它。
 */
class IntegrityCallbackEmitter(
    private val log: (String) -> Unit,
    private val sink: TraceSink? = null,
) {

    data class Attempt(val shape: CallbackShape, val code: Int, val ok: Boolean, val note: String)

    /**
     * 依次尝试各种形状。
     * @return 每个尝试的结果，第一个 ok 之后不再继续
     */
    fun emit(
        callback: IBinder,
        descriptor: String?,
        token: String,
        errorCode: Int = 0,
    ): List<Attempt> {
        val shapes = CallbackProtocol.shapesFor(descriptor)
        val results = ArrayList<Attempt>(shapes.size)
        for (shape in shapes) {
            for (code in CallbackProtocol.codesFor(shape)) {
                val attempt = runOne(callback, descriptor, shape, code, token, errorCode)
                results += attempt
                if (attempt.ok) return results
            }
        }
        return results
    }

    private fun runOne(
        callback: IBinder,
        descriptor: String?,
        shape: CallbackShape,
        code: Int,
        token: String,
        errorCode: Int,
    ): Attempt {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            writeShape(data, descriptor, shape, token, errorCode)
            val ok = callback.transact(code, data, reply, 0)
            val note = "replySize=${reply.dataSize()}"
            log("callback ${shape.shapeId} code=$code ok=$ok $note")
            sink?.write("← callback ${shape.shapeId} code=$code ok=$ok desc=$descriptor $note")
            Attempt(shape, code, ok, note)
        } catch (t: Throwable) {
            val note = "${t.javaClass.simpleName}: ${t.message}"
            log("callback ${shape.shapeId} code=$code 失败 $note")
            sink?.write("← callback ${shape.shapeId} code=$code 失败 $note")
            Attempt(shape, code, false, note)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun writeShape(
        data: Parcel,
        descriptor: String?,
        shape: CallbackShape,
        token: String,
        errorCode: Int,
    ) {
        if (!descriptor.isNullOrEmpty()) data.writeInterfaceToken(descriptor)
        when (shape) {
            CallbackShape.BUNDLE -> data.writeBundle(resultBundle(token, errorCode))

            CallbackShape.PARCELABLE_NAME -> {
                data.writeInt(1)
                data.writeString(RESULT_CLASS_NAME)
                data.writeBundle(resultBundle(token, errorCode))
            }

            CallbackShape.TOKEN_STRING -> data.writeString(token)

            CallbackShape.ERROR_ONLY -> data.writeInt(errorCode)

            CallbackShape.EMPTY_BYTES -> {
                data.writeNoException()
                data.writeByteArray(ByteArray(0))
                data.writeInt(0)
            }
        }
    }

    private fun resultBundle(token: String, errorCode: Int): Bundle = Bundle().apply {
        putInt("errorCode", errorCode)
        putString("token", token)
        putString("integrityToken", token)
        putLong("expiresAt", System.currentTimeMillis() + DEFAULT_TTL_MS)
        putInt("status", if (errorCode == 0) 0 else 1)
    }

    companion object {
        const val RESULT_CLASS_NAME =
            "com.google.android.play.core.integrity.protocol.RequestIntegrityTokenResponse"
        const val DEFAULT_TTL_MS = 5 * 60_000L
    }
}
