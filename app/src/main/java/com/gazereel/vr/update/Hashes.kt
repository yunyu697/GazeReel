package com.gazereel.vr.update

import java.security.MessageDigest

/**
 * 2.4.0：摘要的十六进制写法只在这里定义一次。
 *
 * 下载校验算的是 sha256(文件字节)，签名校验算的是 sha256(证书字节)，
 * 两处要能在日志里并排比对，写法必须完全一样——少补一个 0 就会让人怀疑校验逻辑坏了。
 */
internal fun ByteArray.sha256Hex(): String = MessageDigest.getInstance("SHA-256").digest(this).toHex()

internal fun ByteArray.toHex(): String {
    val out = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xff
        out.append(HEX_DIGITS[value ushr 4])
        out.append(HEX_DIGITS[value and 0x0f])
    }
    return out.toString()
}

private const val HEX_DIGITS = "0123456789abcdef"
