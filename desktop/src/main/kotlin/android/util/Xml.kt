package android.util

/** Androids XML-Leser ist kXML2 – am PC derselbe. */
object Xml {
    fun newPullParser(): org.xmlpull.v1.XmlPullParser = org.kxml2.io.KXmlParser()
}
