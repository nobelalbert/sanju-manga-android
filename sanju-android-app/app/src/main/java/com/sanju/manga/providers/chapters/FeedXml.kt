package com.sanju.manga.providers.chapters

import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

internal fun feedRoot(xml: String): Element {
    // Android does not support every Xerces feature. Reject DTDs before parsing the decoded character stream.
    require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true))
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
        isExpandEntityReferences = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
    }
    return factory.newDocumentBuilder().apply {
        setEntityResolver { _, _ -> throw SAXException("External XML references are disabled") }
    }.parse(InputSource(StringReader(xml))).documentElement
}

internal fun Element.children(tag: String): List<Element> = (0 until childNodes.length)
    .mapNotNull { childNodes.item(it) as? Element }.filter { it.localName == tag }

internal fun Element.value(tag: String) = children(tag).firstOrNull()?.textContent?.trim().orEmpty()

internal fun episodeNumber(title: String): String? =
    Regex("""(?i)(?:\b(?:chapter|ch|episode|ep|issue)\.?\s*|#|^)(\d+(?:\.\d+)?)""")
        .find(title)?.groupValues?.get(1)
