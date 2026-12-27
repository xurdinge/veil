package app.veil.scan

import app.veil.browser.Tab

/** The origin is captured on entry, never inferred from whichever tab happens to be current later. */
class ScanRequest(val vault: Boolean, val tab: Tab?, val imageUrl: String? = null, val translate: Boolean = false) {
    // A system picker can stop the Activity; its result must retain its original container.
    var pickingPhoto = false
}
