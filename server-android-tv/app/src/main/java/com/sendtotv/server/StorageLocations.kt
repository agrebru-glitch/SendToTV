package com.sendtotv.server

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

/**
 * Где можно хранить песочницу без дополнительных разрешений:
 *  - внутренняя память приложения (по умолчанию, как в v1.0);
 *  - папки приложения на общей памяти и на подключённых USB-накопителях / SD-картах
 *    (Context.getExternalFilesDirs). Они удаляются вместе с приложением — так и пишем в описании.
 */
object StorageLocations {

    data class Location(val dir: File, val title: String, val removable: Boolean) {
        val freeBytes: Long get() = try { dir.usableSpace } catch (e: Exception) { 0L }
    }

    fun internal(context: Context) = context.filesDir

    fun resolve(context: Context, path: String?): File {
        if (path != null) {
            val dir = File(path)
            // накопитель могли отключить — тогда временно работаем во внутренней памяти
            if (dir.exists() && dir.canWrite()) return File(dir, "sandbox")
        }
        return File(internal(context), "sandbox")
    }

    fun list(context: Context): List<Location> {
        val out = ArrayList<Location>()
        out.add(Location(internal(context), context.getString(R.string.storage_internal), false))
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        context.getExternalFilesDirs(null).filterNotNull().forEach { dir ->
            if (Environment.getExternalStorageState(dir) != Environment.MEDIA_MOUNTED) return@forEach
            val vol = try { sm.getStorageVolume(dir) } catch (e: Exception) { null }
            val removable = vol?.isRemovable ?: Environment.isExternalStorageRemovable(dir)
            val name = vol?.getDescription(context)
            val title = if (removable) context.getString(R.string.storage_removable, name ?: "USB")
            else context.getString(R.string.storage_shared)
            out.add(Location(dir, title, removable))
        }
        return out
    }

    /** Текущее расположение (каталог-родитель папки sandbox). */
    fun current(context: Context): File = SandboxStore.get(context).root.parentFile ?: internal(context)
}
