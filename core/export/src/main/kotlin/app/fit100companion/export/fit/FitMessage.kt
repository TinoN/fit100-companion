package app.fit100companion.export.fit

/** One field value of a FIT message. Values are already scaled to their stored integer form. */
sealed class FitValue {
    abstract val num: Int
    abstract val type: FitBaseType
    abstract val size: Int

    data class Scalar(override val num: Int, override val type: FitBaseType, val value: Long) : FitValue() {
        override val size: Int get() = type.size
    }

    data class Array(override val num: Int, override val type: FitBaseType, val values: List<Long>) : FitValue() {
        init {
            require(values.isNotEmpty()) { "FIT array field $num must not be empty" }
        }

        override val size: Int get() = type.size * values.size
    }

    data class Text(override val num: Int, val value: String) : FitValue() {
        override val type: FitBaseType get() = FitBaseType.STRING
        val bytes: ByteArray get() = value.toByteArray(Charsets.UTF_8) + 0
        override val size: Int get() = bytes.size
    }
}

/** A developer field value; [num] refers to a field described by a field_description message. */
data class FitDeveloperValue(
    val num: Int,
    val type: FitBaseType,
    val value: Long,
    val developerDataIndex: Int = 0,
)

/** A FIT data message: a global message number plus its field values. */
class FitMessage(
    val globalNumber: Int,
    val fields: List<FitValue>,
    val developerFields: List<FitDeveloperValue> = emptyList(),
) {
    init {
        require(fields.map { it.num }.toSet().size == fields.size) { "duplicate field in message $globalNumber" }
    }

    /** Two messages share a definition when this key is equal. */
    internal val definitionKey: List<Any> =
        listOf(globalNumber) +
            fields.map { Triple(it.num, it.size, it.type.id) } +
            developerFields.map { listOf("dev", it.num, it.type.size, it.developerDataIndex) }
}

/** Builds a [FitMessage], silently skipping null values so optional data stays optional. */
class FitMessageBuilder(private val globalNumber: Int) {
    private val fields = mutableListOf<FitValue>()
    private val developerFields = mutableListOf<FitDeveloperValue>()

    fun put(num: Int, type: FitBaseType, value: Long?) = apply {
        if (value != null) fields += FitValue.Scalar(num, type, value)
    }

    fun putArray(num: Int, type: FitBaseType, values: List<Long>?) = apply {
        if (!values.isNullOrEmpty()) fields += FitValue.Array(num, type, values)
    }

    fun putText(num: Int, value: String?) = apply {
        if (value != null) fields += FitValue.Text(num, value)
    }

    fun putDeveloper(field: FitDeveloperField, value: Long?) = apply {
        if (value != null) developerFields += FitDeveloperValue(field.num, field.type, value)
    }

    fun build() = FitMessage(globalNumber, fields.toList(), developerFields.toList())
}

/** A developer field our app defines, described in the file by a field_description message. */
data class FitDeveloperField(
    val num: Int,
    val name: String,
    val type: FitBaseType,
    val units: String?,
    val nativeMessage: Int,
)
