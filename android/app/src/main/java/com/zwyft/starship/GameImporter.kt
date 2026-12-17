package com.zwyft.starship

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.util.Locale

data class GameStatus(val valid: Boolean, val files: Int, val bytes: Long, val message: String)

data class ImportProgress(val copiedBytes: Long, val totalBytes: Long, val files: Int, val current: String)

class ImportCancelled : Exception("Import cancelled")

/**
 * Copies the user's extracted game folder from a Storage Access Framework tree into app storage.
 * The engine uses normal file IO, so the tree is copied once into `getExternalFilesDir(null)/game`.
 */
object GameImporter {
    private val REQUIRED = listOf(
        "sys/main.dol",
        "sys/boot.bin",
        "sys/bi2.bin",
        "sys/fst.bin",
        "sys/tmd.bin",
        "sys/ticket.bin",
    )

    private data class Doc(val id: String, val name: String, val isDir: Boolean, val size: Long)

    private data class Entry(val uri: Uri, val relative: String, val size: Long)

    fun gameDir(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "game")

    fun stagingDir(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "game-staging")

    fun scan(context: Context): GameStatus {
        val dir = gameDir(context)
        if (!dir.isDirectory) return GameStatus(false, 0, 0, "Game files are missing.")
        val missing = missingMarkers(dir)
        if (missing.isNotEmpty()) {
            return GameStatus(false, 0, 0, "Game files are incomplete: missing ${missing.joinToString(", ")}")
        }
        var files = 0
        var bytes = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) {
                files++
                bytes += file.length()
            }
        }
        return GameStatus(true, files, bytes, "Game files found: $files files, ${formatBytes(bytes)}")
    }

    fun deleteGame(context: Context) {
        deleteRecursively(gameDir(context))
    }

    fun importTree(
        context: Context,
        treeUri: Uri,
        progress: (ImportProgress) -> Unit,
        cancelled: () -> Boolean,
    ) {
        val resolver = context.contentResolver
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootChildren = listChildren(resolver, treeUri, rootId)
        val gameRootId = when {
            hasDir(rootChildren, "sys") && hasDir(rootChildren, "files") -> rootId
            else -> {
                val data = rootChildren.firstOrNull { it.isDir && it.name.equals("DATA", ignoreCase = true) }
                    ?: throw IOException("Select the folder that contains both sys and files.")
                val dataChildren = listChildren(resolver, treeUri, data.id)
                if (hasDir(dataChildren, "sys") && hasDir(dataChildren, "files")) {
                    data.id
                } else {
                    throw IOException("Select the folder that contains both sys and files.")
                }
            }
        }

        val entries = mutableListOf<Entry>()
        collect(resolver, treeUri, gameRootId, "", entries)
        if (entries.isEmpty()) throw IOException("The selected folder is empty.")

        val totalBytes = entries.sumOf { if (it.size > 0L) it.size else 0L }
        val target = context.getExternalFilesDir(null) ?: throw IOException("External app storage is not available.")
        val margin = 64L * 1024L * 1024L
        val usable = target.usableSpace
        if (usable < totalBytes + margin) {
            throw IOException("Not enough free space: need ${formatBytes(totalBytes + margin)}, have ${formatBytes(usable)}.")
        }

        val staging = stagingDir(context)
        deleteRecursively(staging)
        if (!staging.mkdirs()) throw IOException("Could not create the staging folder.")
        File(staging, ".import-incomplete").writeText("")

        var copied = 0L
        var done = 0
        try {
            val buffer = ByteArray(1024 * 1024)
            for (entry in entries) {
                if (cancelled()) throw ImportCancelled()
                val outFile = File(staging, entry.relative)
                outFile.parentFile?.mkdirs()
                val input = resolver.openInputStream(entry.uri) ?: throw IOException("Could not open ${entry.relative}.")
                input.use { source ->
                    outFile.outputStream().use { sink ->
                        while (true) {
                            if (cancelled()) throw ImportCancelled()
                            val read = source.read(buffer)
                            if (read < 0) break
                            sink.write(buffer, 0, read)
                            copied += read
                            progress(ImportProgress(copied, totalBytes, done, entry.relative))
                        }
                    }
                }
                done++
                progress(ImportProgress(copied, totalBytes, done, entry.relative))
            }

            val missing = missingMarkers(staging)
            if (missing.isNotEmpty()) {
                throw IOException("The selected folder is missing ${missing.joinToString(", ")}.")
            }

            val game = gameDir(context)
            val old = File(game.parentFile, "game-old")
            deleteRecursively(old)
            if (game.exists() && !game.renameTo(old)) {
                throw IOException("Could not move the old game folder.")
            }
            if (!staging.renameTo(game)) {
                if (old.exists()) old.renameTo(game)
                throw IOException("Could not put the imported game files in place.")
            }
            deleteRecursively(old)
            File(game, ".import-incomplete").delete()
        } catch (e: Throwable) {
            deleteRecursively(staging)
            throw e
        }
    }

    private fun missingMarkers(dir: File): List<String> {
        val missing = mutableListOf<String>()
        for (marker in REQUIRED) {
            val file = File(dir, marker)
            if (!file.isFile || file.length() <= 0L) missing += marker
        }
        if (!File(dir, "files").isDirectory) missing += "files/"
        return missing
    }

    private fun hasDir(children: List<Doc>, name: String): Boolean =
        children.any { it.isDir && it.name.equals(name, ignoreCase = true) }

    private fun listChildren(resolver: ContentResolver, treeUri: Uri, parentId: String): List<Doc> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val out = mutableListOf<Doc>()
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2) ?: ""
                val size = if (cursor.isNull(3)) -1L else cursor.getLong(3)
                out += Doc(id, name, mime == DocumentsContract.Document.MIME_TYPE_DIR, size)
            }
        }
        return out
    }

    private fun collect(
        resolver: ContentResolver,
        treeUri: Uri,
        parentId: String,
        prefix: String,
        out: MutableList<Entry>,
    ) {
        for (doc in listChildren(resolver, treeUri, parentId)) {
            if (doc.name == "." || doc.name == "..") continue
            val name = doc.name.replace('/', '_')
            val relative = if (prefix.isEmpty()) name else "$prefix/$name"
            if (doc.isDir) {
                collect(resolver, treeUri, doc.id, relative, out)
            } else {
                out += Entry(DocumentsContract.buildDocumentUriUsingTree(treeUri, doc.id), relative, doc.size)
            }
        }
    }

    private fun deleteRecursively(file: File) {
        if (file.exists()) file.deleteRecursively()
    }

    fun formatBytes(bytes: Long): String {
        val gib = 1024.0 * 1024.0 * 1024.0
        val mib = 1024.0 * 1024.0
        return when {
            bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / gib)
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / mib)
            bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
