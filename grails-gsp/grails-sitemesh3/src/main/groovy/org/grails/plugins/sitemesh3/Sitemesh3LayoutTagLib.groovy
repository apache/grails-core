/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package org.grails.plugins.sitemesh3

import jakarta.servlet.http.HttpServletRequest

import org.springframework.beans.factory.annotation.Autowired

import grails.artefact.TagLibrary
import grails.compiler.GrailsCompileStatic
import grails.gsp.TagLib
import org.grails.buffer.FastStringWriter
import org.grails.buffer.GrailsPrintWriter
import org.grails.buffer.StreamCharBuffer
import org.grails.encoder.CodecLookup
import org.grails.encoder.Encoder
import org.grails.gsp.compiler.GrailsLayoutPreprocessor

/**
 * SiteMesh 3 counterpart of {@code GrailsLayoutTagLib}: populates a
 * {@link Sitemesh3CapturedPage} at GSP render time so that SiteMesh 3 can
 * decorate without parsing the HTML.
 *
 * <p>Registered under the {@code grailsLayout} namespace because the GSP
 * compile-time preprocessor ({@link GrailsLayoutPreprocessor}) rewrites
 * {@code <head>}, {@code <body>}, etc. to {@code <grailsLayout:capture*>}
 * tags.</p>
 */
@GrailsCompileStatic
@TagLib
class Sitemesh3LayoutTagLib implements TagLibrary {

    static String namespace = 'grailsLayout'

    /**
     * Encodes the attribute values of every tag the layout preprocessor captures. Declared here
     * rather than filled in by name, so that it is wired in an application whose tag libraries are
     * beans of the context rather than artefacts of a plugin.
     */
    @Autowired
    CodecLookup codecLookup

    def captureTagContent(GrailsPrintWriter writer, String tagname, Map attrs, Object body, boolean noEndTagForEmpty = false) {
        writeTagContent(writer, tagname, attrs, body, noEndTagForEmpty, null)
    }

    private Object writeTagContent(GrailsPrintWriter writer, String tagname, Map attrs, Object body,
                                   boolean noEndTagForEmpty, Map<Object, String> renderedAttrs) {
        Object content = null
        if (body != null) {
            if (body instanceof Closure) {
                content = ((Closure) body).call()
            } else {
                content = body
            }
        }

        if (content instanceof StreamCharBuffer) {
            ((StreamCharBuffer) content).setPreferSubChunkWhenWritingToOtherBuffer(true)
        }
        writer << '<'
        writer << tagname
        boolean useXmlClosingForEmptyTag = false
        if (attrs) {
            Object xmlClosingString = attrs.remove(GrailsLayoutPreprocessor.XML_CLOSING_FOR_EMPTY_TAG_ATTRIBUTE_NAME)
            if (xmlClosingString == '/') {
                useXmlClosingForEmptyTag = true
            }
            Encoder htmlEncoder = codecLookup?.lookupEncoder('HTML')
            attrs.each { k, v ->
                writer << ' '
                writer << k
                writer << '="'
                Object renderedValue = htmlEncoder != null ? htmlEncoder.encode(v) : v
                writer << renderedValue
                writer << '"'
                renderedAttrs?.put(k, renderedValue == null ? '' : renderedValue.toString())
            }
        }

        if (content) {
            writer << '>'
            writer << content
            writer << '</'
            writer << tagname
            writer << '>'
        } else {
            if (!useXmlClosingForEmptyTag) {
                writer << '>'
                if (!noEndTagForEmpty) {
                    writer << '</'
                    writer << tagname
                    writer << '>'
                }
            } else {
                writer << '/>'
            }
        }
        content
    }

    StreamCharBuffer wrapContentInBuffer(Object content) {
        if (content instanceof Closure) {
            content = ((Closure) content).call()
        }
        if (!(content instanceof StreamCharBuffer)) {
            FastStringWriter stringWriter = new FastStringWriter()
            // A literal tag body can stay in its original String chunk.
            if (content instanceof String) {
                stringWriter.buffer.setSubStringChunkMinSize(0)
            }
            stringWriter.print(content)
            StreamCharBuffer newbuffer = stringWriter.buffer
            newbuffer.setPreferSubChunkWhenWritingToOtherBuffer(true)
            return newbuffer
        }
        (StreamCharBuffer) content
    }

    protected Sitemesh3CapturedPage findCapturedPage(HttpServletRequest request) {
        (Sitemesh3CapturedPage) request.getAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE)
    }

    /**
     * Captures the {@code <head>} section of a GSP page into the
     * {@link Sitemesh3CapturedPage} so the layout can inline it without
     * re-parsing HTML. Invoked automatically by the GSP compile-time
     * preprocessor; not intended for direct use in templates.
     */
    def captureHead(Map attrs, Closure body) {
        Object content = captureTagContent(out, 'head', attrs, body)
        if (content != null) {
            Sitemesh3CapturedPage page = findCapturedPage(request)
            if (page != null) {
                page.setHeadBuffer(wrapContentInBuffer(content))
            }
        }
    }

    /**
     * Captures the {@code <body>} section of a GSP page, including any
     * {@code body} attributes (e.g. {@code onload}), into the
     * {@link Sitemesh3CapturedPage}. Invoked automatically by the GSP
     * compile-time preprocessor; not intended for direct use in templates.
     *
     * @attr onload optional — body onload handler, stored as {@code body.onload}
     * @attr class optional — body CSS class, stored as {@code body.class}
     */
    def captureBody(Map attrs, Closure body) {
        Sitemesh3CapturedPage page = findCapturedPage(request)
        Map<Object, String> renderedAttrs = page != null && attrs ? new LinkedHashMap<Object, String>() : null
        Object content = writeTagContent(out, 'body', attrs, body, false, renderedAttrs)
        if (page != null && content != null) {
            page.setBodyBuffer(wrapContentInBuffer(content))
            page.recordBodyTag(openTag('body', renderedAttrs))
            if (renderedAttrs) {
                for (Map.Entry<Object, String> attr : renderedAttrs.entrySet()) {
                    String name = attr.key.toString()
                    page.addProperty("body.${name.toLowerCase()}".toString(), attrs.get(attr.key)?.toString(), attr.value)
                }
                if (!isReadAsWritten(renderedAttrs)) {
                    page.requireParseOnReuse()
                }
            }
        }
    }

    /**
     * Captures the text content of the {@code <title>} element and stores
     * it as the {@code title} property of the {@link Sitemesh3CapturedPage}.
     * Invoked automatically by the GSP compile-time preprocessor; not
     * intended for direct use in templates.
     */
    def captureTitle(Map attrs, Closure body) {
        Sitemesh3CapturedPage page = findCapturedPage(request)
        Object content = captureTagContent(out, 'title', attrs, body)
        if (page != null && content != null) {
            page.captureTitle(content instanceof StreamCharBuffer ? (StreamCharBuffer) content : content.toString())
        }
    }

    /**
     * Wraps the {@code <title>} tag body in a {@link StreamCharBuffer} and
     * registers it with the {@link Sitemesh3CapturedPage} so that the layout's
     * {@code <g:layoutTitle>} can render it verbatim. Invoked automatically
     * by the GSP compile-time preprocessor; not intended for direct use.
     */
    def wrapTitleTag(Map attrs, Closure body) {
        if (body != null) {
            Sitemesh3CapturedPage page = findCapturedPage(request)
            if (page != null) {
                StreamCharBuffer wrapped = wrapContentInBuffer(body)
                page.setTitleBuffer(wrapped)
                out << wrapped
            } else if (body instanceof Closure) {
                out << ((Closure) body).call()
            }
        }
    }

    /**
     * Captures {@code <meta>} tag attributes and registers them as page
     * properties (e.g. {@code meta.layout}, {@code meta.author}) on the
     * {@link Sitemesh3CapturedPage}. Invoked automatically by the GSP
     * compile-time preprocessor; not intended for direct use in templates.
     *
     * @attr name optional — the {@code name} attribute of the meta tag
     * @attr content optional — the {@code content} attribute value to store
     * @attr http-equiv optional — the {@code http-equiv} attribute of the meta tag
     */
    def captureMeta(Map attrs, Closure body) {
        Sitemesh3CapturedPage page = findCapturedPage(request)
        Map<Object, String> renderedAttrs = page != null ? new LinkedHashMap<Object, String>() : null
        writeTagContent(out, 'meta', attrs, body, true, renderedAttrs)
        if (page == null) {
            return
        }
        // The lookups below miss a name such as CONTENT, which a parser accepts.
        // Reusing the markup around such a tag needs a parse.
        if (isReadAsWritten(renderedAttrs)) {
            page.recordMetaTag(openTag('meta', renderedAttrs), renderedAttrs.get('name'),
                    renderedAttrs.get('http-equiv'), renderedAttrs.get('content'))
        } else {
            page.recordUnreadableMetaTag()
        }
        if (renderedAttrs.containsKey('content')) {
            String valueStr = attrs.content?.toString()
            if (attrs.name) {
                page.addProperty("meta.${attrs.name}".toString(), valueStr)
                page.addProperty("meta.${attrs.name.toString().toLowerCase()}".toString(), valueStr)
            } else if (attrs['http-equiv']) {
                String httpEquiv = attrs['http-equiv'] as String
                List<String> httpEquivFormats = [httpEquiv, httpEquiv.toLowerCase()]
                if (httpEquiv.equalsIgnoreCase('content-type')) {
                    httpEquivFormats << 'Content-Type'
                }
                for (String format : httpEquivFormats) {
                    page.addProperty("meta.http-equiv.${format}".toString(), valueStr)
                }
            }
        }
    }

    // Whether a parser finds the attributes that were captured. It keeps the case and the
    // dots of a name, the capture does not, and a value that is not escaped can end early.
    private static boolean isReadAsWritten(Map<Object, String> renderedAttrs) {
        for (Map.Entry<Object, String> attr : renderedAttrs.entrySet()) {
            String name = attr.key.toString()
            if (name != name.toLowerCase() || name.contains('.') || attr.value.contains('"') || attr.value.contains('<')) {
                return false
            }
        }
        true
    }

    // The tag as writeTagContent emits it, up to its closing bracket.
    private static String openTag(String tagname, Map<Object, String> renderedAttrs) {
        StringBuilder tag = new StringBuilder('<').append(tagname)
        for (Map.Entry<Object, String> attr : (renderedAttrs ?: Collections.<Object, String> emptyMap()).entrySet()) {
            tag.append(' ').append(attr.key).append('="').append(attr.value).append('"')
        }
        tag.toString()
    }

    /**
     * Captures a named content block from a GSP page into the
     * {@link Sitemesh3CapturedPage} so it can be retrieved in the layout
     * via {@code <g:pageProperty name="page.<tag>">}. Equivalent to SiteMesh 2's
     * {@code <content tag="...">} but populated at GSP render time rather
     * than via HTML parsing.
     *
     * @attr tag REQUIRED the name of the content block (e.g. {@code navbar})
     */
    def captureContent(Map attrs, Closure body) {
        if (body != null) {
            Sitemesh3CapturedPage page = findCapturedPage(request)
            if (page != null && attrs.tag) {
                page.addContentBuffer(attrs.tag as String, wrapContentInBuffer(body))
            }
        }
    }

    /**
     * Adds a named parameter to the {@link Sitemesh3CapturedPage}, accessible
     * in the layout via {@code <g:pageProperty name="page.<name>">}.
     * Equivalent to SiteMesh 2's {@code <parameter name="..." value="..."/>}.
     *
     * @attr name REQUIRED the parameter name
     * @attr value REQUIRED the parameter value
     */
    def parameter(Map attrs, Closure body) {
        Sitemesh3CapturedPage page = findCapturedPage(request)
        String name = attrs.name?.toString()
        String val = attrs.value?.toString()
        if (page != null && name && val != null) {
            page.addProperty("page.${name}".toString(), val)
        }
    }
}
