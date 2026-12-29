package app.veil.browser

// The session, document messaging and view types used by the shared browser features.
typealias WebSession = org.mozilla.geckoview.GeckoSession
typealias DocumentExtension = org.mozilla.geckoview.WebExtension
typealias DocumentPort = org.mozilla.geckoview.WebExtension.Port
typealias PortListener = org.mozilla.geckoview.WebExtension.PortDelegate
typealias DocumentListener = org.mozilla.geckoview.WebExtension.MessageDelegate
typealias WebSurface = VeilGeckoView
typealias IncomingResponse = org.mozilla.geckoview.WebResponse
typealias DateKind = org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt.Type

const val SYSTEM_WEBVIEW = false
