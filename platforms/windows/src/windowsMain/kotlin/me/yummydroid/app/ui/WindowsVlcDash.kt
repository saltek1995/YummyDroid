package me.yummydroid.app.ui

import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.w3c.dom.Element

/** Replace static MPD addresses with opaque routes. Only numeric segment values come from LibVLC. */
internal class VlcDashRoutes(
    private val address: String,
    private val register: (HttpUrl) -> String,
) {
    private val templates = ConcurrentHashMap<String, HttpUrl>()

    fun resolve(path: String): HttpUrl? {
        val template = templates[path.substringBefore('?')] ?: return null
        val numbers = path.substringAfter('?').split(',')
        if (numbers.any { !segmentNumber.matches(it) }) return null
        val url = template.toString()
        if (numbers.size != variable.findAll(url).count()) return null
        val values = numbers.iterator()
        return variable.replace(url) { values.next() }.toHttpUrlOrNull()
    }

    private fun route(url: HttpUrl): String {
        require(desktopWebUri(url.toString()) != null)
        val fields = variable.findAll(url.toString()).map { it.value }.toList()
        if (fields.isEmpty()) return register(url)
        require(fields.size <= 8 && templates.size < 4096)
        val path = "/${UUID.randomUUID()}"
        templates[path] = url
        return "$address$path?" + fields.joinToString(",")
    }

    fun rewriteVlcDash(root: Element, origin: HttpUrl): ByteArray {
        val document = root.ownerDocument
        var expandedElements = 0

        fun rewriteRepresentation(group: Element, base: HttpUrl, segments: Element?) {
            if (base != origin) {
                val local = document.createElementNS(group.namespaceURI, "BaseURL")
                local.textContent = register(base)
                group.insertBefore(local, group.firstChild)
            }
            if (segments == null) return
            // A single inherited timeline can otherwise be copied into thousands of renditions.
            expandedElements += 1 + segments.getElementsByTagName("*").length
            require(expandedElements <= 50_000)
            val definition = segments.cloneNode(true) as Element
            group.appendChild(definition)
            for (node in definition.children() + definition) {
                for (name in urlAttributes) {
                    if (!node.hasAttribute(name)) continue
                    val link = node.getAttribute(name)
                        .replace("\$RepresentationID\$", group.getAttribute("id"))
                        .replace("\$Bandwidth\$", group.getAttribute("bandwidth"))
                    node.setAttribute(name, route(requireNotNull(base.resolve(link))))
                }
            }
        }

        // A template can be inherited from the adaptation set but resolve against a different
        // BaseURL for every representation. Resolve it at the leaf so the upstream URL stays private.
        fun rewrite(group: Element, parent: HttpUrl, inherited: Element?, depth: Int) {
            require(depth <= 3)
            val children = group.children()
            val baseNodes = children.filter { it.localName == "BaseURL" }
            val addressing = children.filter { it.localName in addressingElements }
            require(baseNodes.size <= 1 && addressing.size <= 1)
            val base = baseNodes.singleOrNull()?.let { node ->
                group.removeChild(node)
                requireNotNull(parent.resolve(node.textContent.trim())).also {
                    require(desktopWebUri(it.toString()) != null)
                }
            } ?: parent
            val segments = addressing.singleOrNull()?.also { group.removeChild(it) } ?: inherited
            if (group.localName != "Representation") {
                for (child in children) {
                    when (child.localName) {
                        "Period", "AdaptationSet", "Representation" -> rewrite(child, base, segments, depth + 1)
                        "Location", "PatchLocation", "UTCTiming", "ContentSteering" -> group.removeChild(child)
                    }
                }
                return
            }
            rewriteRepresentation(group, base, segments)
        }
        rewrite(root, origin, null, 0)
        return ByteArrayOutputStream().use { out ->
            TransformerFactory.newInstance().newTransformer().transform(DOMSource(root), StreamResult(out))
            out.toByteArray()
        }
    }

    private fun Element.children(): List<Element> = buildList {
        var child = firstChild
        while (child != null) {
            if (child is Element) add(child)
            child = child.nextSibling
        }
    }

    private companion object {
        val addressingElements = setOf("SegmentTemplate", "SegmentList", "SegmentBase")
        val urlAttributes = setOf("media", "initialization", "index", "bitstreamSwitching", "sourceURL")
        val variable = Regex("""\$(?:Number|Time)(?:%0\d{1,2}d)?\$""")
        val segmentNumber = Regex("""[0-9]{1,20}""")
    }
}
