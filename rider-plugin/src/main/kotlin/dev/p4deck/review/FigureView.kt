package dev.p4deck.review

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.netty.handler.codec.http.QueryStringDecoder
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.network.CefRequest
import java.awt.BorderLayout
import java.io.File
import java.net.URI
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Shows the figure pages `p4review` renders (diagrams, 3D scenes, live demos). Links in the pages are
 * handled rather than followed: an entry link selects the entry in the review tree, a link to the
 * IDE's diff endpoint opens the diff, other web links go to the system browser.
 */
internal interface FigureView : Disposable {
    val component: JComponent

    /** Shows [html], a whole page; does nothing when it is already shown. */
    fun show(html: String)

    companion object {
        /** Host of the entry links in figure pages; never resolved. */
        const val ENTRY_HOST = "p4deck.local"

        /**
         * An embedded browser when JCEF is available (it is an optional plugin), else a link that opens
         * the page in the system browser.
         */
        fun create(parent: Disposable, onEntry: (String) -> Unit, onDiff: (path: String, line: Int?, old: Boolean) -> Unit): FigureView {
            val view = try {
                if (JBCefApp.isSupported()) JcefFigureView(onEntry, onDiff) else null
            } catch (e: LinkageError) {
                logger<FigureView>().info("JCEF is not available; figures open in the system browser", e)
                null
            } ?: ExternalFigureView()
            Disposer.register(parent, view)
            return view
        }

        /** Follows the IDE theme: the page has light and dark colours, chosen by a class on <html>. */
        fun themed(html: String): String {
            val theme = if (JBColor.isBright()) "light" else "dark"
            val bg = ColorUtil.toHtmlColor(UIUtil.getPanelBackground())
            return html.replaceFirst("<html lang=\"en\">", "<html lang=\"en\" class=\"$theme\" style=\"--bg:$bg\">")
        }
    }
}

private class JcefFigureView(
    private val onEntry: (String) -> Unit,
    private val onDiff: (path: String, line: Int?, old: Boolean) -> Unit,
) : FigureView {
    private val browser = JBCefBrowser()
    private var shown: String? = null

    override val component: JComponent get() = browser.component

    init {
        Disposer.register(this, browser)
        browser.jbCefClient.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(cef: CefBrowser?, frame: CefFrame?, request: CefRequest?, userGesture: Boolean, isRedirect: Boolean): Boolean {
                val url = request?.url ?: return false
                return handleLink(url, userGesture)
            }
        }, browser.cefBrowser)
    }

    override fun show(html: String) {
        if (html == shown) return
        shown = html
        browser.loadHTML(FigureView.themed(html))
    }

    /** True when the navigation is handled here (and must not happen in the page). Called off the EDT. */
    private fun handleLink(url: String, userGesture: Boolean): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.scheme != "http" && uri.scheme != "https") return false
        val app = ApplicationManager.getApplication()
        when {
            uri.host == FigureView.ENTRY_HOST && uri.path.startsWith("/entry/") -> {
                val id = uri.path.removePrefix("/entry/")
                app.invokeLater { onEntry(id) }
            }
            uri.path == "/api/p4deck/diff" -> {
                val params = QueryStringDecoder(url).parameters()
                val path = params["path"]?.firstOrNull() ?: return true
                val line = params["line"]?.firstOrNull()?.toIntOrNull()
                val old = params["side"]?.firstOrNull() == "old"
                app.invokeLater { onDiff(path, line, old) }
            }
            userGesture -> BrowserUtil.browse(url)
            else -> return false
        }
        return true
    }

    override fun dispose() = Unit
}

/** Without JCEF: a link that writes the page to a temporary file and opens it in the system browser. */
private class ExternalFigureView : FigureView {
    private var page = ""
    override val component: JComponent = JPanel(BorderLayout()).apply {
        add(ActionLink("Open the figures in a browser") {
            val file = FileUtil.createTempFile("p4review-figure", ".html", true)
            File(file.path).writeText(FigureView.themed(page))
            BrowserUtil.browse(file)
        }.apply { border = JBUI.Borders.empty(8) }, BorderLayout.NORTH)
    }

    override fun show(html: String) {
        page = html
    }

    override fun dispose() = Unit
}
