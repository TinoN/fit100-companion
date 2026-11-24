package app.fit100companion.export

import org.w3c.dom.Document
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/** Parses exported XML namespace-aware, failing on any well-formedness error. */
fun parseXml(bytes: ByteArray): Document =
    DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(bytes.inputStream())

fun Element.children(ns: String, local: String): List<Element> {
    val list = getElementsByTagNameNS(ns, local)
    return (0 until list.length).map { list.item(it) as Element }.filter { it.parentNode == this }
}

fun Element.child(ns: String, local: String): Element? = children(ns, local).singleOrNull()

fun Element.childText(ns: String, local: String): String? = child(ns, local)?.textContent

fun Element.descendants(ns: String, local: String): List<Element> {
    val list = getElementsByTagNameNS(ns, local)
    return (0 until list.length).map { list.item(it) as Element }
}
