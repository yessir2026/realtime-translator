package com.example.translator.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 把 16bit LE PCM 封装成标准 WAV 文件，供云端 Whisper / 本地识别读取。 */
object WavWriter {
    fun writePcm(file: File, pcm: ByteArray, sampleRate: Int) {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataLen = pcm.size

        RandomAccessFile(file, "rw").use { out ->
            out.setLength(0)
            out.write(header(44 + dataLen, sampleRate, byteRate, blockAlign, bitsPerSample, dataLen))
            out.write(pcm)
        }
    }

    private fun header(
        fileSize: Int,
        sampleRate: Int,
        byteRate: Int,
        blockAlign: Int,
        bitsPerSample: Int,
        dataLen: Int
    ): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt(fileSize - 8)
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(1)             // PCM
        b.putShort(1)             // 单声道
        b.putInt(sampleRate)
        b.putInt(byteRate)
        b.putShort(blockAlign.toShort())
        b.putShort(bitsPerSample.toShort())
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataLen)
        return b.array()
    }
}
