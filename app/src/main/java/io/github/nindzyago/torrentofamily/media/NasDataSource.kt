package io.github.nindzyago.torrentofamily.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import io.github.nindzyago.torrentofamily.data.Bytes

/** Feeds Media3 from the NAS. The file itself stays open in [NasFiles] between the jumps of the player. */
@OptIn(UnstableApi::class)
internal class NasDataSource(private val source: () -> Bytes) : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var bytes: Bytes? = null
    private var at = 0L
    private var left = 0L

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val file = source()
        if (dataSpec.position > file.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        at = dataSpec.position
        left = file.size - at
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) left = minOf(left, dataSpec.length)
        bytes = file
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val file = bytes
        if (file == null || left <= 0) return C.RESULT_END_OF_INPUT
        val n = file.read(at, buffer, offset, minOf(length.toLong(), left).toInt())
        if (n <= 0) return C.RESULT_END_OF_INPUT
        at += n
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        if (bytes != null) {
            bytes = null
            transferEnded()
        }
    }

    class Factory(private val source: () -> Bytes) : DataSource.Factory {
        override fun createDataSource(): DataSource = NasDataSource(source)
    }

    companion object {
        fun uri(path: String): Uri = Uri.Builder().scheme("nas").path(path).build()
    }
}
