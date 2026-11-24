package app.fit100companion.protocol.link

/** How the Fit100 M presents itself over Bluetooth LE. */
object Fit100Gatt {
    private fun uuid16(short: Int) = "0000%04x-0000-1000-8000-00805f9b34fb".format(short)

    /** The IDO service. */
    val SERVICE: String = uuid16(0x0AF0)

    /** Requests from the phone, framed and short. */
    val WRITE: String = uuid16(0x0AF6)

    /** Answers and events from the watch. */
    val NOTIFY: String = uuid16(0x0AF7)

    /** Client characteristic configuration descriptor, written to turn notifications on. */
    val CCCD: String = uuid16(0x2902)

    /** Advertised name prefix. */
    const val NAME_PREFIX = "FIT100 M"

    /** Manufacturer id in the advertisement. */
    const val MANUFACTURER_ID = 0x1F54

    /** ATT MTU the phone asks for; the watch may agree on less. */
    const val PREFERRED_MTU = 247

    /**
     * Largest piece the phone ever writes, whatever MTU the link agreed on (rule 13 of
     * `docs/fit100-protocol.md`): the watch never sent a notification larger than 244 bytes and no
     * larger phone write was ever proven safe, so every request is cut at this size.
     */
    const val MAX_WRITE_PIECE = 244

    /** ATT MTU every BLE link starts with. */
    const val DEFAULT_MTU = 23
}
