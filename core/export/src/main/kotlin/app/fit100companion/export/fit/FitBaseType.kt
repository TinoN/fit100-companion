package app.fit100companion.export.fit

/**
 * FIT base types, as defined in the public FIT protocol description.
 *
 * @property id the base type byte written into definition messages.
 * @property size the size of one value in bytes (strings are sized per field).
 * @property invalid the raw value meaning "no value".
 */
enum class FitBaseType(val id: Int, val size: Int, val invalid: Long) {
    ENUM(0x00, 1, 0xFF),
    SINT8(0x01, 1, 0x7F),
    UINT8(0x02, 1, 0xFF),
    SINT16(0x83, 2, 0x7FFF),
    UINT16(0x84, 2, 0xFFFF),
    SINT32(0x85, 4, 0x7FFFFFFF),
    UINT32(0x86, 4, 0xFFFFFFFFL),
    STRING(0x07, 1, 0x00),
    UINT8Z(0x0A, 1, 0x00),
    UINT16Z(0x8B, 2, 0x0000),
    UINT32Z(0x8C, 4, 0x00000000),
    BYTE(0x0D, 1, 0xFF),
}
