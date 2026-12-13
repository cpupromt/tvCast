package ru.tvcast.ir

/** Кнопки пульта. */
enum class Key(val label: String) {
    POWER("⏻"), INPUT("Источник"), MUTE("🔇"),
    VOL_UP("Гр +"), VOL_DOWN("Гр −"), CH_UP("Кан +"), CH_DOWN("Кан −"),
    UP("▲"), DOWN("▼"), LEFT("◀"), RIGHT("▶"), OK("OK"),
    BACK("Назад"), HOME("Домой"), MENU("Меню"),
    D1("1"), D2("2"), D3("3"), D4("4"), D5("5"), D6("6"), D7("7"), D8("8"), D9("9"), D0("0"),
}

/** Набор кодов одного вида пультов. */
data class CodeSet(
    val id: String,
    val title: String,
    val protocol: Protocol,
    val address: Int,
    val keys: Map<Key, Int>,
)

private fun digits(vararg codes: Int): Map<Key, Int> {
    val k = listOf(Key.D0, Key.D1, Key.D2, Key.D3, Key.D4, Key.D5, Key.D6, Key.D7, Key.D8, Key.D9)
    return k.zip(codes.toList()).toMap()
}

/**
 * База ИК‑кодов. Чтобы добавить свой телевизор — допишите сюда CodeSet
 * (протокол, адрес и коды кнопок можно найти по модели ТВ в базах вроде IRDB).
 */
object IrCodes {

    val sets: List<CodeSet> = listOf(
        CodeSet(
            "samsung", "Samsung", Protocol.SAMSUNG, 0x07,
            mapOf(
                Key.POWER to 0x02, Key.INPUT to 0x01, Key.MUTE to 0x0F,
                Key.VOL_UP to 0x07, Key.VOL_DOWN to 0x0B, Key.CH_UP to 0x12, Key.CH_DOWN to 0x10,
                Key.UP to 0x60, Key.DOWN to 0x61, Key.LEFT to 0x65, Key.RIGHT to 0x62, Key.OK to 0x68,
                Key.BACK to 0x58, Key.HOME to 0x79, Key.MENU to 0x1A,
            ) + digits(0x11, 0x04, 0x05, 0x06, 0x08, 0x09, 0x0A, 0x0C, 0x0D, 0x0E)
        ),
        CodeSet(
            "lg", "LG", Protocol.NEC, 0x04,
            mapOf(
                Key.POWER to 0x08, Key.INPUT to 0x0B, Key.MUTE to 0x09,
                Key.VOL_UP to 0x02, Key.VOL_DOWN to 0x03, Key.CH_UP to 0x00, Key.CH_DOWN to 0x01,
                Key.UP to 0x40, Key.DOWN to 0x41, Key.LEFT to 0x07, Key.RIGHT to 0x06, Key.OK to 0x44,
                Key.BACK to 0x28, Key.HOME to 0x7C, Key.MENU to 0x43,
            ) + digits(0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19)
        ),
        CodeSet(
            "sony", "Sony", Protocol.SONY12, 0x01,
            mapOf(
                Key.POWER to 21, Key.INPUT to 37, Key.MUTE to 20,
                Key.VOL_UP to 18, Key.VOL_DOWN to 19, Key.CH_UP to 16, Key.CH_DOWN to 17,
                Key.UP to 116, Key.DOWN to 117, Key.LEFT to 52, Key.RIGHT to 51, Key.OK to 101,
                Key.HOME to 96,
            ) + digits(9, 0, 1, 2, 3, 4, 5, 6, 7, 8)
        ),
        CodeSet(
            "philips6", "Philips (новые, RC6)", Protocol.RC6, 0x00,
            mapOf(
                Key.POWER to 0x0C, Key.INPUT to 0x38, Key.MUTE to 0x0D,
                Key.VOL_UP to 0x10, Key.VOL_DOWN to 0x11, Key.CH_UP to 0x4C, Key.CH_DOWN to 0x4D,
                Key.UP to 0x58, Key.DOWN to 0x59, Key.LEFT to 0x5A, Key.RIGHT to 0x5B, Key.OK to 0x5C,
                Key.BACK to 0x0A, Key.HOME to 0x54,
            ) + digits(0, 1, 2, 3, 4, 5, 6, 7, 8, 9)
        ),
        CodeSet(
            "philips5", "Philips (старые, RC5)", Protocol.RC5, 0x00,
            mapOf(
                Key.POWER to 12, Key.INPUT to 56, Key.MUTE to 13,
                Key.VOL_UP to 16, Key.VOL_DOWN to 17, Key.CH_UP to 32, Key.CH_DOWN to 33,
                Key.UP to 80, Key.DOWN to 81, Key.LEFT to 85, Key.RIGHT to 86, Key.OK to 87,
                Key.MENU to 82,
            ) + digits(0, 1, 2, 3, 4, 5, 6, 7, 8, 9)
        ),
        CodeSet(
            "toshiba", "Toshiba", Protocol.NEC, 0x40,
            mapOf(
                Key.POWER to 0x12, Key.INPUT to 0x0F, Key.MUTE to 0x10,
                Key.VOL_UP to 0x1A, Key.VOL_DOWN to 0x1E, Key.CH_UP to 0x1B, Key.CH_DOWN to 0x1F,
            ) + digits(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09)
        ),
    )

    /** Марки в мастере. null — перебрать все наборы (для марок, которых нет в базе, например BQ). */
    val brands: List<Pair<String, List<String>?>> = listOf(
        "BQ" to null,
        "Samsung" to listOf("samsung"),
        "LG" to listOf("lg"),
        "Sony" to listOf("sony"),
        "Philips" to listOf("philips6", "philips5"),
        "Toshiba" to listOf("toshiba"),
        "Другая марка" to null,
    )

    fun byId(id: String?) = sets.firstOrNull { it.id == id }
}
