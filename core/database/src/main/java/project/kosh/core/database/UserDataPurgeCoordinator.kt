package project.kosh.core.database

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Listener invoked when local user data, database tables, and caches are purged.
 */
fun interface UserDataPurgeListener {
    fun onUserDataPurged()
}

/**
 * Coordinates complete local data teardown upon account switch or new registration.
 *
 * Wipes all Room SQLite tables, removes decrypted thumbnail disk caches, deletes temporary
 * streaming buffers, and notifies registered listeners so no cryptographic metadata or
 * preview leaks across accounts.
 */
@Singleton
class UserDataPurgeCoordinator @Inject constructor(
    private val database: KoshDatabase,
    @ApplicationContext private val context: Context
) {
    private val listeners = CopyOnWriteArrayList<UserDataPurgeListener>()

    fun registerListener(listener: UserDataPurgeListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun unregisterListener(listener: UserDataPurgeListener) {
        listeners.remove(listener)
    }

    /**
     * Executes complete teardown of local user data on [Dispatchers.IO].
     */
    suspend fun purgeAllUserData() = withContext(Dispatchers.IO) {
        purgeAllUserDataInternal()
    }

    /**
     * Blocking teardown variant for synchronous initialization paths.
     */
    fun purgeAllUserDataBlocking() {
        purgeAllUserDataInternal()
    }

    /**
     * Returns `true` if any media assets exist in the local Room index.
     */
    suspend fun hasExistingUserData(): Boolean = withContext(Dispatchers.IO) {
        try {
            database.mediaAssetDao().getCount() > 0
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun purgeAllUserDataInternal() {
        runCatching { database.clearAllTables() }
        clearThumbnailDiskCache()
        clearTemporaryCacheFiles()
        notifyListeners()
    }

    private fun clearThumbnailDiskCache() {
        runCatching {
            val thumbnailDir = File(context.cacheDir, "kosh_thumbnails")
            if (thumbnailDir.exists()) {
                thumbnailDir.listFiles()?.forEach { it.delete() }
            } else {
                thumbnailDir.mkdirs()
            }
        }
    }

    private fun clearTemporaryCacheFiles() {
        runCatching {
            val tempFiles = context.cacheDir.listFiles { _, name ->
                name != "kosh_thumbnails" && (
                    name.startsWith("kosh_") ||
                        name.startsWith("temp_") ||
                        name.startsWith("thumb_dl_") ||
                        name.endsWith(".bin") ||
                        name.endsWith(".tmp")
                    )
            }
            tempFiles?.forEach { file ->
                runCatching {
                    if (file.isDirectory) file.deleteRecursively() else file.delete()
                }
            }
        }
    }

    private fun notifyListeners() {
        listeners.forEach { listener ->
            runCatching { listener.onUserDataPurged() }
        }
    }
}
