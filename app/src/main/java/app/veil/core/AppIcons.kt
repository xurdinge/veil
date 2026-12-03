package app.veil.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.graphics.drawable.AdaptiveIconDrawable
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.exifinterface.media.ExifInterface
import app.veil.BrowserActivity
import app.veil.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class AppIconPreset(val id: String, @param:androidx.annotation.StringRes val labelId: Int, val resource: Int, val launcher: String) {
    BLACK("black",R.string.ui_default,R.mipmap.ic_launcher,"MainActivity"),
    WHITE("white",R.string.ui_white,R.mipmap.ic_launcher_white,"LauncherWhite"),
    INDIGO("indigo",R.string.ui_indigo,R.mipmap.ic_launcher_indigo,"LauncherIndigo"),
    MIST("mist",R.string.ui_mist,R.mipmap.ic_launcher_mist,"LauncherMist"),
    AMBER("amber",R.string.icon_amber,R.mipmap.ic_launcher_amber,"LauncherAmber"),
    AURORA("aurora",R.string.icon_aurora,R.mipmap.ic_launcher_aurora,"LauncherAurora"),
    ROSE("rose",R.string.icon_rose,R.mipmap.ic_launcher_rose,"LauncherRose"),
    ORBIT("orbit",R.string.icon_orbit,R.mipmap.ic_launcher_orbit,"LauncherOrbit"),
    ;
    val label: String get() = tr(labelId)

    fun component(context: Context) = ComponentName(context.packageName,"${context.packageName}.$launcher")
}

/** Launcher aliases keep browser links enabled. A user image is an explicit pinned shortcut. */
class AppIcons(private val context: Context, private val prefs: Prefs) {
    private val pm get() = context.packageManager
    private val custom = File(context.noBackupFilesDir,"launcher-icon.png")
    val current get() = AppIconPreset.entries.firstOrNull { it.id == prefs.appIcon } ?: AppIconPreset.BLACK

    fun preview(preset: AppIconPreset): Bitmap {
        val drawable = requireNotNull(ContextCompat.getDrawable(context,preset.resource)).mutate()
        if (drawable !is AdaptiveIconDrawable) return drawable.toBitmap(192,192)
        // Use one consistent preview shape; launcher masks vary by device.
        drawable.setBounds(0,0,192,192)
        return Bitmap.createBitmap(192,192,Bitmap.Config.ARGB_8888).also { image ->
            Canvas(image).let { canvas -> drawable.background.draw(canvas); drawable.foreground.draw(canvas) }
        }
    }

    suspend fun restore() = withContext(Dispatchers.IO) {
        val active = AppIconPreset.entries.filter { preset ->
            when (pm.getComponentEnabledSetting(preset.component(context))) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> preset == AppIconPreset.BLACK
                else -> false
            }
        }
        if (active != listOf(current)) select(current)
    }

    suspend fun select(preset: AppIconPreset) = withContext(Dispatchers.IO) {
        val states = AppIconPreset.entries.map { candidate ->
            candidate.component(context) to if (candidate == preset) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        if (Build.VERSION.SDK_INT >= 33) {
            pm.setComponentEnabledSettings(states.map { (component,state) ->
                PackageManager.ComponentEnabledSetting(component,state,PackageManager.DONT_KILL_APP)
            })
        } else {
            // Enable the replacement first, so an interrupted change never removes the only entry.
            pm.setComponentEnabledSetting(preset.component(context),PackageManager.COMPONENT_ENABLED_STATE_ENABLED,PackageManager.DONT_KILL_APP)
            states.filter { it.first != preset.component(context) }.forEach { (component,state) ->
                pm.setComponentEnabledSetting(component,state,PackageManager.DONT_KILL_APP)
            }
        }
        withContext(Dispatchers.Main) { prefs.appIcon = preset.id }
        runCatching {
            val shortcuts = context.getSystemService(ShortcutManager::class.java)
            if (shortcuts.pinnedShortcuts.any { it.id == CUSTOM_ID }) loadCustom()?.let { image ->
                try { shortcuts.updateShortcuts(listOf(shortcut(image))) } finally { image.recycle() }
            }
        }
    }

    /** Decode in memory, retain only the explicitly selected and cropped icon. Call off main. */
    fun importCustom(uri: Uri): Bitmap {
        val decoded = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)) { decoder,info,_ ->
                val largest = maxOf(info.size.width,info.size.height)
                val scale = minOf(1.0,1024.0/largest)
                decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),(info.size.height*scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it,null,bounds) }
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { tr(R.string.ui_could_not_read_image) }
            var sample = 1
            while (maxOf(bounds.outWidth,bounds.outHeight)/sample > 1024) sample *= 2
            val original = context.contentResolver.openInputStream(uri).use {
                requireNotNull(BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply { inSampleSize = sample })) { tr(R.string.ui_could_not_read_image) }
            }
            val orientation = context.contentResolver.openInputStream(uri).use { input ->
                input?.let { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL) }
            }
            val matrix = Matrix().apply {
                when (orientation) {
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f,1f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f,-1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f,1f) }
                    ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                    ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(270f); postScale(-1f,1f) }
                    ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
                }
            }
            if (matrix.isIdentity) original else Bitmap.createBitmap(original,0,0,original.width,original.height,matrix,true).also { original.recycle() }
        }
        val icon = Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888)
        try {
            val size = minOf(decoded.width,decoded.height)
            val left = (decoded.width-size)/2; val top = (decoded.height-size)/2
            Canvas(icon).apply {
                drawColor(android.graphics.Color.WHITE)
                drawBitmap(decoded,Rect(left,top,left+size,top+size),Rect(0,0,512,512),Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            }
            val file = AtomicFile(custom)
            val stream = file.startWrite()
            try { check(icon.compress(Bitmap.CompressFormat.PNG,100,stream)); file.finishWrite(stream) }
            catch (e: Throwable) { file.failWrite(stream); throw e }
            return icon
        } catch (e: Throwable) { icon.recycle(); throw e }
        finally { decoded.recycle() }
    }

    fun loadCustom(): Bitmap? = if (custom.isFile) BitmapFactory.decodeFile(custom.absolutePath) else null

    fun backupCustom(): ByteArray? = if (custom.isFile && custom.length() <= 2*1024*1024) custom.readBytes() else null

    fun validateCustom(bytes: ByteArray) {
        require(bytes.size in 8..(2*1024*1024))
        require(bytes.take(8) == listOf(137.toByte(),80.toByte(),78.toByte(),71.toByte(),13.toByte(),10.toByte(),26.toByte(),10.toByte()))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outWidth == 512 && bounds.outHeight == 512)
        requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)).recycle()
    }

    fun restoreCustom(bytes: ByteArray?) {
        if (bytes == null) { check(!custom.exists() || custom.delete()); return }
        validateCustom(bytes)
        val file = AtomicFile(custom); val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (e: Throwable) { file.failWrite(output); throw e }
    }

    internal fun shortcut(image: Bitmap): ShortcutInfo = ShortcutInfo.Builder(context,CUSTOM_ID)
        .setShortLabel("Veil").setLongLabel("Veil")
        .setActivity(current.component(context))
        .setIcon(Icon.createWithAdaptiveBitmap(image))
        .setIntent(Intent(context,BrowserActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
        .build()

    fun pinCustom(): Boolean {
        val manager = context.getSystemService(ShortcutManager::class.java)
        if (!manager.isRequestPinShortcutSupported) return false
        val image = loadCustom() ?: return false
        return try { manager.requestPinShortcut(shortcut(image),null) } finally { image.recycle() }
    }

    companion object { const val CUSTOM_ID = "veil-custom-icon" }
}
