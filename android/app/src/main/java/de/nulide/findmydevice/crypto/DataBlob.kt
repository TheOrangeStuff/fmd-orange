package de.nulide.findmydevice.crypto

sealed class DataBlobType(val label: String) {
    object Command : DataBlobType("command")
    object Location : DataBlobType("location")
    object Picture : DataBlobType("picture")
    object Status : DataBlobType("status")

    companion object {
        fun fromLabel(label: String): DataBlobType? {
            return when (label) {
                "command" -> Command
                "location" -> Location
                "picture" -> Picture
                "status" -> Status
                else -> null
            }
        }

        fun all(): List<DataBlobType> {
            return listOf(Location, Picture, Command, Status)
        }
    }
}

data class EncryptedDataBlob(
    val uniqueId: ByteArray,
    val unixMillis: Long,
    val type: String,
    val ciphertext: ByteArray,
)
