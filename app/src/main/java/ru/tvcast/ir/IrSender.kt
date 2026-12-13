package ru.tvcast.ir

import android.content.Context
import android.hardware.ConsumerIrManager

/**
 * Кодирует ИК‑команды в импульсы и отправляет через ИК‑порт телефона.
 * Длительности — в микросекундах, начиная с «вспышки» (mark).
 */
class IrSender(context: Context) {

    private val ir = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager

    /** Есть ли в телефоне ИК‑передатчик. */
    val available: Boolean get() = ir?.hasIrEmitter() == true

    private var rc5Toggle = false
    private var rc6Toggle = false

    fun send(protocol: Protocol, address: Int, command: Int) {
        val m = ir ?: error("Нет ИК‑порта")
        val (freq, pattern) = when (protocol) {
            Protocol.NEC -> 38000 to nec(address, command, extended = false)
            Protocol.NEC_EXT -> 38000 to nec(address, command, extended = true)
            Protocol.SAMSUNG -> 38000 to samsung(address, command)
            Protocol.SONY12 -> 40000 to sony(address, command, bits = 5)
            Protocol.SONY15 -> 40000 to sony(address, command, bits = 8)
            Protocol.RC5 -> 36000 to rc5(address, command)
            Protocol.RC6 -> 36000 to rc6(address, command)
        }
        m.transmit(freq, pattern)
    }

    // NEC: 9 мс + 4.5 мс, затем 32 бита младшим вперёд
    private fun nec(address: Int, command: Int, extended: Boolean): IntArray {
        val p = ArrayList<Int>()
        p += 9000; p += 4500
        val a0 = address and 0xFF
        val a1 = if (extended) (address shr 8) and 0xFF else a0.inv() and 0xFF
        listOf(a0, a1, command and 0xFF, command.inv() and 0xFF).forEach { pulseByte(p, it, 560, 560, 1690) }
        p += 560
        p += 40000 // пауза после кадра
        return p.toIntArray()
    }

    // Samsung32: как NEC, но заголовок 4.5 + 4.5 мс и адрес повторяется дважды
    private fun samsung(address: Int, command: Int): IntArray {
        val p = ArrayList<Int>()
        p += 4500; p += 4500
        listOf(address and 0xFF, address and 0xFF, command and 0xFF, command.inv() and 0xFF)
            .forEach { pulseByte(p, it, 560, 560, 1690) }
        p += 560
        p += 46000
        return p.toIntArray()
    }

    private fun pulseByte(p: MutableList<Int>, byte: Int, mark: Int, zero: Int, one: Int) {
        for (i in 0 until 8) {
            p += mark
            p += if ((byte shr i) and 1 == 1) one else zero
        }
    }

    // Sony SIRC: 7 бит команды + 5 (или 8) бит адреса, кадр повторяется 3 раза каждые 45 мс
    private fun sony(address: Int, command: Int, bits: Int): IntArray {
        val frame = ArrayList<Int>()
        frame += 2400; frame += 600
        for (i in 0 until 7) { frame += if ((command shr i) and 1 == 1) 1200 else 600; frame += 600 }
        for (i in 0 until bits) { frame += if ((address shr i) and 1 == 1) 1200 else 600; frame += 600 }
        val used = frame.sum()
        frame[frame.size - 1] = 600 + (45000 - used).coerceAtLeast(10000)
        val all = ArrayList<Int>()
        repeat(3) { all += frame }
        return all.toIntArray()
    }

    // Philips RC5: манчестерский код, полубит 889 мкс
    private fun rc5(address: Int, command: Int): IntArray {
        rc5Toggle = !rc5Toggle
        val bits = ArrayList<Int>()
        bits += 1
        bits += if (command >= 64) 0 else 1 // 7‑й бит команды (RC5X)
        bits += if (rc5Toggle) 1 else 0
        for (i in 4 downTo 0) bits += (address shr i) and 1
        for (i in 5 downTo 0) bits += (command shr i) and 1
        val levels = ArrayList<Boolean>() // true = вспышка
        bits.forEach { b -> if (b == 1) { levels += false; levels += true } else { levels += true; levels += false } }
        return levelsToPattern(levels, 889, tailGap = 90000)
    }

    // Philips RC6 (режим 0): полубит 444 мкс
    private fun rc6(address: Int, command: Int): IntArray {
        rc6Toggle = !rc6Toggle
        val t = 444
        val levels = ArrayList<Boolean>()
        repeat(6) { levels += true }; repeat(2) { levels += false } // заголовок
        fun bit(b: Int, width: Int = 1) {
            if (b == 1) { repeat(width) { levels += true }; repeat(width) { levels += false } }
            else { repeat(width) { levels += false }; repeat(width) { levels += true } }
        }
        bit(1)                       // стартовый бит
        repeat(3) { bit(0) }         // режим 000
        bit(if (rc6Toggle) 1 else 0, width = 2) // бит‑переключатель двойной ширины
        for (i in 7 downTo 0) bit((address shr i) and 1)
        for (i in 7 downTo 0) bit((command shr i) and 1)
        return levelsToPattern(levels, t, tailGap = 90000)
    }

    private fun levelsToPattern(levels: List<Boolean>, unit: Int, tailGap: Int): IntArray {
        val out = ArrayList<Int>()
        var i = 0
        while (i < levels.size && !levels[i]) i++ // первый элемент должен быть вспышкой
        var cur = true
        var len = 0
        while (i < levels.size) {
            if (levels[i] == cur) len += unit
            else { out += len; cur = levels[i]; len = unit }
            i++
        }
        if (cur) { out += len; out += tailGap } else out += len + tailGap
        return out.toIntArray()
    }
}

enum class Protocol { NEC, NEC_EXT, SAMSUNG, SONY12, SONY15, RC5, RC6 }
