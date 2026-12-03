package app.veil.download

import app.veil.R
import app.veil.core.tr
import app.veil.browser.ResourceKind
import java.util.Locale

/** Browsing categories are derived without changing the persisted resource kind. */
enum class DownloadCategory(@param:androidx.annotation.StringRes private val labelId: Int) {
    ALL(R.string.ui_all), VIDEO(R.string.ui_video), AUDIO(R.string.ui_audio), IMAGE(R.string.ui_images), DOCUMENT(R.string.ui_documents), OTHER(R.string.ui_other);
    val label: String get() = tr(labelId)


    fun matches(task: DownloadTask): Boolean = this == ALL || this == classify(task.resource.kind,task.resource.mime,task.name)

    companion object {
        private val documentExtensions = setOf("pdf","doc","docx","xls","xlsx","ppt","pptx","txt","csv","tsv",
            "md","markdown","rtf","odt","ods","odp","epub","mobi","azw","azw3","pages","numbers","key")
        private val documentMimes = setOf("application/pdf","application/msword","application/vnd.ms-excel",
            "application/vnd.ms-powerpoint","application/rtf","text/rtf","text/plain","text/csv","text/tab-separated-values",
            "text/markdown","application/epub+zip","application/x-mobipocket-ebook","application/vnd.amazon.ebook",
            "application/vnd.apple.pages","application/vnd.apple.numbers","application/vnd.apple.keynote")

        internal fun classify(kind: ResourceKind, mime: String, name: String): DownloadCategory = when (kind) {
            ResourceKind.VIDEO -> VIDEO
            ResourceKind.AUDIO -> AUDIO
            ResourceKind.IMAGE -> IMAGE
            ResourceKind.SUBTITLE -> DOCUMENT
            ResourceKind.OTHER -> {
                val type = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
                val extension = name.substringAfterLast('.',"").trim().lowercase(Locale.ROOT)
                if (type in documentMimes || type.startsWith("application/vnd.openxmlformats-officedocument.") ||
                    type.startsWith("application/vnd.oasis.opendocument.") || extension in documentExtensions) DOCUMENT else OTHER
            }
        }
    }
}
