package io.github.nindzyago.torrentofamily.core

/** An error of the native core. [code]: auth, notfound, denied, offline, timeout, cancelled, bad, other. */
class NasException(val code: String, message: String) : java.io.IOException("$code: $message")

/** Told from a worker thread that [FamilyCore.library] has something new; [total] is 0 while it is not known yet. */
fun interface ScanListener {
    fun onChange(done: Int, total: Int)
}

/**
 * The Rust core (rust/src/jni.rs). Every call blocks and may be made from any thread except the main one.
 * Paths are `/Share/folder/file`. Failures throw [NasException]. Only [remove] changes anything on the NAS.
 */
object FamilyCore {
    init { System.loadLibrary("familycore") }

    /**
     * Makes a handle; touches no network. [config] is JSON:
     * {"kind":"smb","host":"…","port":445,"user":"…","password":"…","share":"Media","cache":"/data/…","cacheMb":200}
     * or {"kind":"folder","dir":"/storage/…/Photos","share":"Photos","cache":…} for a folder of the box, "dir" for one posing
     * as the NAS, or {"kind":"pictures","cache":…,"cacheMb":200} for nothing but the cache of small pictures.
     * With "server", the name the server gives itself, another address does not make it another server.
     * With "as":"Photos 2" the paths begin with that name, and "share" may be a folder in a share; with "pictures":false
     * there is no cache of small pictures.
     */
    @JvmStatic external fun open(config: String): Long
    @JvmStatic external fun close(handle: Long)

    /** Connects and signs in; returns the names of the shares as a JSON array (empty when the server does not tell). */
    @JvmStatic external fun check(handle: Long): String

    /** The folders in [path] of the file server, or its shares when it is empty, to choose from: a JSON array of [name, how it is shown]. */
    @JvmStatic external fun folders(handle: Long, path: String): String

    /** The file server has another address now; what works stays connected. */
    @JvmStatic external fun moved(handle: Long, host: String, port: Int)

    /**
     * Choices of the user, JSON: {"cinema":{"/Media/X":true},"covers":{"/Media/X/Trip":"/Media/X/Trip/a.jpg"},"hidden":["/Media/X/b.jpg"]}.
     * Hidden files are left out everywhere; a folder and an album name them apart, under "hidden".
     */
    @JvmStatic external fun configure(handle: Long, settings: String)

    /** The last known library as JSON, at once and without the network. */
    @JvmStatic external fun library(handle: Long): String
    /** Walks the NAS and updates [library]; returns when done. Only one runs at a time, a second call returns at once. */
    @JvmStatic external fun refresh(handle: Long, listener: ScanListener)
    @JvmStatic external fun cancelRefresh(handle: Long)

    /** A folder as JSON; with [fresh] false only from the cache, null when it is not there. */
    @JvmStatic external fun folder(handle: Long, path: String, fresh: Boolean): String?
    /** Everything below a folder as JSON; [fresh] as in [folder]. */
    @JvmStatic external fun album(handle: Long, path: String, fresh: Boolean): String?
    /**
     * Deletes files from the NAS for good. [files] is JSON: [{"p":path,"s":size,"m":time}]; the answer is a JSON array with
     * a word for each: "ok" (it is gone), "changed" (another file is there now, not touched), "kept" (a Final Cut library
     * or a DVD needs it), "early" (the archive is not walked yet, so nobody knows what needs it), or the code of an error.
     */
    @JvmStatic external fun remove(handle: Long, files: String): String

    /**
     * Which of the file [names] (a JSON array) some Final Cut library of this source may lead to, as a JSON array: they may
     * lie in another source. Fails while this one was not read to the end yet.
     */
    @JvmStatic external fun needed(handle: Long, names: String): String

    /** Folders that match what was said or typed, best first, JSON. Uses the cached library only. */
    @JvmStatic external fun search(handle: Long, query: String): String

    /**
     * The small picture stored inside a photo (or its THM file): 6 bytes, then a JPEG; null when there is none.
     * Byte 0: EXIF orientation 1..8; byte 1: 0; bytes 2-3 and 4-5: width and height of the full picture divided by 4
     * (big endian, 0 = unknown), so that black bars of the preview can be cut off.
     */
    @JvmStatic external fun preview(handle: Long, path: String, size: Long): ByteArray?
    /** One whole picture out of an MP4 or MOV, still packed, see KeyFrame.of; null when it is not for a plain decoder. */
    @JvmStatic external fun keyframe(handle: Long, path: String): ByteArray?
    /** The full picture ready for a decoder: the file itself, or for CR2 the JPEG inside. Byte 0: orientation to apply (0 = the decoder does it). */
    @JvmStatic external fun photo(handle: Long, path: String, size: Long, maxBytes: Long): ByteArray

    @JvmStatic external fun fopen(handle: Long, path: String): Long
    @JvmStatic external fun fsize(file: Long): Long
    /** Reads into [buffer]; returns the number of bytes, -1 at the end of the file. */
    @JvmStatic external fun fread(file: Long, offset: Long, buffer: ByteArray, start: Int, length: Int): Int
    @JvmStatic external fun fclose(file: Long)

    /** The cache of pictures on the box; the oldest go when it is over its limit. */
    @JvmStatic external fun cacheGet(handle: Long, key: String): ByteArray?
    @JvmStatic external fun cachePut(handle: Long, key: String, data: ByteArray)
    @JvmStatic external fun cacheSize(handle: Long): Long
    /** Gives it another limit; what does not fit any more goes at once. */
    @JvmStatic external fun cacheLimit(handle: Long, megabytes: Int)
    @JvmStatic external fun cacheClear(handle: Long)
}
