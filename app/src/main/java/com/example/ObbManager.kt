package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object ObbManager {

    private const val PREFS_NAME = "cosmo_obb_prefs"
    private const val KEY_OBB_TREE_URI = "obb_saf_tree_uri"

    sealed class ObbInstallResult {
        data class Copied(val count: Int) : ObbInstallResult()
        data object NotRequired : ObbInstallResult()
        data object NeedsLegacyStoragePermission : ObbInstallResult()
        data class NeedsSafFolderPermission(val packageName: String) : ObbInstallResult()
        data class Error(val message: String) : ObbInstallResult()
    }

    fun hasObbAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            getPersistedObbTreeUri(context) != null
        }
    }

    fun getObbAccessSummary(context: Context): String {
        return if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            if (hasObbAccess(context)) {
                "Android ${Build.VERSION.RELEASE}: Legacy storage write permission granted for Android/obb."
            } else {
                "Android ${Build.VERSION.RELEASE}: Storage write permission required for OBB files. Tap to grant."
            }
        } else {
            if (getPersistedObbTreeUri(context) != null) {
                "Android ${Build.VERSION.RELEASE} (Scoped Storage): SAF folder permission granted."
            } else {
                "Android ${Build.VERSION.RELEASE} (Scoped Storage): Direct Android/obb access restricted; tap to grant SAF folder if supported by your device."
            }
        }
    }

    fun saveSafTreeUri(context: Context, uri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_OBB_TREE_URI, uri.toString())
            .apply()
    }

    fun getPersistedObbTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_OBB_TREE_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val persisted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isWritePermission
        }
        return if (persisted) uri else null
    }

    fun createSafObbPickerIntent(): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val initialUri = Uri.parse(
                    "content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fobb"
                )
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri)
            }
        }
    }

    fun installObbFiles(
        context: Context,
        packageName: String,
        obbFiles: List<File>
    ): ObbInstallResult {
        if (obbFiles.isEmpty()) return ObbInstallResult.NotRequired

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            if (!hasObbAccess(context)) {
                return ObbInstallResult.NeedsLegacyStoragePermission
            }
            return copyViaLegacyFileSystem(packageName, obbFiles)
        }

        val treeUri = getPersistedObbTreeUri(context)
            ?: return ObbInstallResult.NeedsSafFolderPermission(packageName)

        return copyViaSafTree(context, treeUri, packageName, obbFiles)
    }

    @Suppress("DEPRECATION")
    private fun copyViaLegacyFileSystem(
        packageName: String,
        obbFiles: List<File>
    ): ObbInstallResult {
        return try {
            val root = Environment.getExternalStorageDirectory()
            val obbDir = File(root, "Android/obb/$packageName")
            if (!obbDir.exists() && !obbDir.mkdirs()) {
                return ObbInstallResult.Error("Unable to create Android/obb/$packageName directory.")
            }
            var copied = 0
            for (src in obbFiles) {
                val safeName = src.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val dest = File(obbDir, safeName)
                FileInputStream(src).use { input ->
                    FileOutputStream(dest).use { output ->
                        input.copyTo(output, 64 * 1024)
                    }
                }
                copied++
            }
            ObbInstallResult.Copied(copied)
        } catch (e: Exception) {
            ObbInstallResult.Error(e.localizedMessage ?: "Failed to copy OBB files.")
        }
    }

    private fun copyViaSafTree(
        context: Context,
        treeUri: Uri,
        packageName: String,
        obbFiles: List<File>
    ): ObbInstallResult {
        return try {
            val resolver = context.contentResolver
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            var targetParentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)

            // If user picked "Android" instead of "Android/obb", navigate/create "obb"
            if (!rootDocId.endsWith("Android/obb", ignoreCase = true) &&
                !rootDocId.endsWith(":obb", ignoreCase = true)
            ) {
                if (rootDocId.endsWith("Android", ignoreCase = true)) {
                    targetParentUri = findOrCreateChildDirectory(resolver, treeUri, targetParentUri, "obb")
                        ?: return ObbInstallResult.Error("Cannot access or create 'obb' folder.")
                }
            }

            val pkgDirUri = findOrCreateChildDirectory(resolver, treeUri, targetParentUri, packageName)
                ?: return ObbInstallResult.Error("Cannot create OBB folder for $packageName.")

            var copied = 0
            for (src in obbFiles) {
                val safeName = src.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                deleteExistingChildIfPresent(resolver, treeUri, pkgDirUri, safeName)
                val destDocUri = DocumentsContract.createDocument(
                    resolver,
                    pkgDirUri,
                    "application/octet-stream",
                    safeName
                ) ?: return ObbInstallResult.Error("Unable to create OBB file $safeName.")

                resolver.openOutputStream(destDocUri, "w")?.use { output ->
                    FileInputStream(src).use { input ->
                        input.copyTo(output, 64 * 1024)
                    }
                } ?: return ObbInstallResult.Error("Unable to write to OBB destination $safeName.")
                copied++
            }
            ObbInstallResult.Copied(copied)
        } catch (e: SecurityException) {
            ObbInstallResult.NeedsSafFolderPermission(packageName)
        } catch (e: Exception) {
            ObbInstallResult.Error(e.localizedMessage ?: "Failed to copy OBB data via Storage Access Framework.")
        }
    }

    private fun findOrCreateChildDirectory(
        resolver: android.content.ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri,
        displayName: String
    ): Uri? {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1)
                val mime = cursor.getString(2)
                if (name == displayName && mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    val childId = cursor.getString(0)
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                }
            }
        }
        return DocumentsContract.createDocument(
            resolver,
            parentDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            displayName
        )
    }

    private fun deleteExistingChildIfPresent(
        resolver: android.content.ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri,
        displayName: String
    ) {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            ),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == displayName) {
                    val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(0))
                    runCatching { DocumentsContract.deleteDocument(resolver, childUri) }
                    return
                }
            }
        }
    }
}
