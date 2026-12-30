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
package org.grails.plugins.web.taglib

import java.nio.CharBuffer
import java.nio.charset.StandardCharsets

import org.sitemesh.DecoratorSelector
import org.sitemesh.SiteMeshContext
import org.sitemesh.content.Content
import org.sitemesh.content.ContentProcessor
import org.sitemesh.content.ContentProperty
import org.sitemesh.webapp.WebAppContext
import org.sitemesh.webapp.contentfilter.ResponseMetaData

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.web.servlet.ViewResolver

import grails.artefact.TagLibrary
import grails.compiler.GrailsCompileStatic
import grails.gsp.TagLib
import grails.util.GrailsStringUtils
import org.grails.buffer.FastStringWriter
import org.grails.buffer.StreamCharBuffer
import org.grails.encoder.CodecLookup
import org.grails.encoder.Encoder
import org.grails.plugins.sitemesh3.CaptureAwareContentProcessor
import org.grails.plugins.sitemesh3.GrailsSiteMeshViewContext
import org.grails.plugins.sitemesh3.Sitemesh3CapturedPage
import org.grails.taglib.TagLibraryLookup
import org.grails.taglib.TagOutput
import org.grails.taglib.encoder.OutputContextLookupHelper
import org.grails.web.util.WebUtils

/**
 * Tags rendered by SiteMesh itself (not the Grails taglib pipeline) when a
 * layout GSP is being processed. Kept in the {@code sitemesh} namespace.
 */
@GrailsCompileStatic
@TagLib
class RenderSitemeshTagLib implements TagLibrary {

    private static final char TAG_OPEN = '<'

    @Autowired
    CodecLookup codecLookup

    // Both come from SiteMesh's view-resolver integration (sitemesh.integration=view-resolver, the
    // default). Its filter integration registers neither, nor does a web unit test or an application
    // that excludes SiteMesh's auto-configuration, and the application still starts: only
    // <g:applyLayout>, which decorates with them, then reports that it cannot.
    @Autowired(required = false)
    ContentProcessor contentProcessor

    @Autowired(required = false)
    DecoratorSelector<SiteMeshContext> decoratorSelector

    // Break the circular dependency
    // RenderSitemeshTagLib -> ViewResolver -> groovyPagesTemplateEngine ->
    // gspTagLibraryLookup -> RenderSitemeshTagLib by deferring resolution.
    // @Qualifier is required because the context has several ViewResolver
    // beans (mvcViewResolver, beanNameViewResolver, groovyMarkupViewResolver,
    // jspViewResolver, gspViewResolver) and autowiring by type is ambiguous.
    @Autowired
    @Lazy
    @Qualifier('jspViewResolver')
    ViewResolver viewResolver

    // Used to invoke <g:include> and <g:render> for the url/action/template
    // content sources, exactly as SiteMesh 2's RenderGrailsLayoutTagLib does.
    // @Lazy for the same circular-dependency reason as the ViewResolver above:
    // gspTagLibraryLookup depends on every taglib bean, including this one.
    @Autowired
    @Lazy
    TagLibraryLookup gspTagLibraryLookup

    /**
     * Apply a layout to a particular block of text or to the given view or template.<br/>
     *
     * &lt;g:applyLayout name="myLayout"&gt;some text&lt;/g:applyLayout&gt;<br/>
     * &lt;g:applyLayout name="myLayout" template="mytemplate" /&gt;<br/>
     * &lt;g:applyLayout name="myLayout" url="https://www.google.com" /&gt;<br/>
     * &lt;g:applyLayout name="myLayout" action="myAction" controller="myController"&gt;<br/>
     *
     * @attr name The name of the layout
     * @attr template Optional. The template to apply the layout to
     * @attr url Optional. The URL to retrieve the content from and apply a layout to
     * @attr action Optional. The action to be called to generate the content to apply the layout to
     * @attr controller Optional. The controller that contains the action that will generate the content to apply the layout to
     * @attr contentType Optional. The content type to use, default is 'text/html'
     * @attr params Optional. The params to pass onto the page object
     * @attr model Optional. The model to pass to the template, include and layout renders as a java.util.Map
     * @attr parse Optional. If true, the content is always parsed by the SiteMesh content processor instead of reusing the GSP-captured page
     */
    // Dispatches via GrailsSiteMeshViewContext so the layout is rendered
    // through Spring's View API rather than RequestDispatcher.forward().
    // Using the default WebAppContext here would re-enter the servlet
    // pipeline on every <g:applyLayout> call, and nesting (applyLayout
    // inside applyLayout inside a Sitemesh3LayoutView render) would tear
    // down the outer request scope before the outer render finished —
    // causing "request is not active anymore" errors.
    def applyLayout(Map attrs, Closure body) {
        if (contentProcessor == null || decoratorSelector == null) {
            throw new IllegalStateException('<g:applyLayout> needs the contentProcessor and decoratorSelector beans ' +
                    'of SiteMesh\'s view-resolver integration, and this application context has none; ' +
                    'sitemesh.integration=filter does not register them')
        }
        def request = getRequest()
        Object savedAttribute = request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE)
        // Save the request-scoped captured page (the one being decorated by the
        // outer SiteMesh render) and push a fresh one for the duration of the
        // content render. The content of <g:applyLayout> may be a full GSP
        // document (whose <head>/<body> the compile-time capture taglibs record
        // into the fresh page) or plain markup with no capture taglibs at all
        // (e.g. the grails-fields embedded fieldset content, or the
        // already-decorated output of a nested <g:applyLayout>). Restoring the
        // outer page afterwards prevents the content fragment from clobbering
        // the outer page's body/title/properties.
        Object savedCapturedPage = request.getAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE)
        String contentType = attrs.contentType ? attrs.contentType as String : 'text/html'
        Map pageParams = attrs.params instanceof Map ? (Map) attrs.params : Collections.emptyMap()
        Map viewModel = attrs.model instanceof Map ? (Map) attrs.model : Collections.emptyMap()
        GrailsSiteMeshViewContext context = new GrailsSiteMeshViewContext(
                contentType, request, response, servletContext,
                contentProcessor, new ResponseMetaData(), false,
                viewResolver, request.getLocale())
        // SiteMesh 2 renders the decorator template with the supplied model
        // (template.make(viewModel) in RenderGrailsLayoutTagLib); mirror that
        // by handing the model to the ViewResolver dispatch that renders the
        // layout view.
        context.setViewModel(viewModel)
        try {
            Sitemesh3CapturedPage bodyPage = new Sitemesh3CapturedPage()
            request.setAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE, bodyPage)

            // Select the content to decorate, mirroring SiteMesh 2's
            // RenderGrailsLayoutTagLib: a remote URL, another controller
            // action's output (via <g:include>), a template or view (via
            // <g:render>) or the tag body. URL and include content never
            // flows through the GSP capture taglibs in SiteMesh 2 (no page
            // is pushed for those paths), so it is always parsed below —
            // the fresh bodyPage is still pushed to keep any capture taglibs
            // that run during the include from clobbering the outer page.
            boolean externalContent = false
            Object renderedBody
            if (attrs.url) {
                externalContent = true
                renderedBody = new URL(attrs.url as String).getText(StandardCharsets.UTF_8.name())
            } else if (attrs.action && attrs.controller) {
                externalContent = true
                Map includeAttrs = new LinkedHashMap(4)
                includeAttrs.put('action', attrs.action)
                includeAttrs.put('controller', attrs.controller)
                includeAttrs.put('params', pageParams)
                includeAttrs.put('model', viewModel)
                renderedBody = TagOutput.captureTagOutput(gspTagLibraryLookup, 'g', 'include',
                        includeAttrs, null, OutputContextLookupHelper.lookupOutputContext())
            } else if (attrs.view || attrs.template) {
                renderedBody = TagOutput.captureTagOutput(gspTagLibraryLookup, 'g', 'render',
                        attrs, null, OutputContextLookupHelper.lookupOutputContext())
            } else {
                renderedBody = body.call()
            }
            CharSequence markup
            if (renderedBody instanceof StreamCharBuffer || renderedBody instanceof String) {
                markup = (CharSequence) renderedBody
            } else {
                markup = new FastStringWriter(renderedBody).buffer
            }
            if (markup instanceof StreamCharBuffer) {
                markup.setPreferSubChunkWhenWritingToOtherBuffer(true)
            }

            boolean forceParse = externalContent || GrailsStringUtils.toBoolean(attrs.parse?.toString())
            boolean defaultRules = contentProcessor instanceof CaptureAwareContentProcessor && contentProcessor.usesDefaultRules()
            // Only the stock rules are known to extract what a nested layout captured.
            Sitemesh3CapturedPage captured = !forceParse && (bodyPage.used || defaultRules) ? bodyPage.captureFor(markup) : null
            Content content
            if (captured != null) {
                if (captured.bodyBuffer == null) {
                    captured.bodyBuffer = asBuffer(markup)
                }
                content = captured
            } else if (!forceParse && defaultRules && isPlainText(markup)) {
                bodyPage.bodyBuffer = asBuffer(markup)
                bodyPage.setRenderedContent(markup)
                content = bodyPage
            } else {
                // A forced parse must not rediscover the capture on the request.
                request.removeAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE)
                CharBuffer data = markup instanceof StreamCharBuffer ?
                        CharBuffer.wrap(markup.toCharArray()) : CharBuffer.wrap(markup)
                content = contentProcessor.build(data, context)
            }

            // Nested layouts may already have materialized their properties.
            // Apply params to the same tree the decorator will read.
            if (!pageParams.isEmpty()) {
                for (Map.Entry entry : pageParams.entrySet()) {
                    if (entry.key != null && entry.value != null) {
                        propertyOf(content, entry.key.toString()).setValue(entry.value.toString())
                    }
                }
            }

            if (attrs.name) {
                request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, attrs.name)
            }
            boolean decorated = false
            String[] decoratorPaths = decoratorSelector.selectDecoratorPaths(content, context)
            for (int i = 0; decoratorPaths != null && i < decoratorPaths.length; i++) {
                Content next = context.decorate(decoratorPaths[i], content)
                if (next == null) {
                    break
                }
                content = next
                decorated = true
            }
            if (decorated) {
                content.getData().writeValueTo(out)
                if (savedCapturedPage instanceof Sitemesh3CapturedPage && content instanceof Sitemesh3CapturedPage) {
                    savedCapturedPage.rememberLayout(content)
                }
            } else {
                // No layout was resolved: emit the undecorated body verbatim,
                // matching SiteMesh 2's GrailsLayoutTagLib which writes the raw
                // content when no decorator is found.
                out << markup
            }
        } finally {
            if (savedCapturedPage != null) {
                request.setAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE, savedCapturedPage)
            } else {
                request.removeAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE)
            }
            if (savedAttribute != null) {
                request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, savedAttribute)
            } else {
                request.removeAttribute(WebUtils.LAYOUT_ATTRIBUTE)
            }
        }
    }

    private static boolean isPlainText(CharSequence markup) {
        if (markup instanceof String) {
            return !markup.contains('<')
        }
        int length = markup.length()
        for (int i = 0; i < length; i++) {
            if (markup.charAt(i) == TAG_OPEN) {
                return false
            }
        }
        return true
    }

    private static StreamCharBuffer asBuffer(CharSequence markup) {
        if (markup instanceof StreamCharBuffer) {
            return (StreamCharBuffer) markup
        }
        FastStringWriter writer = new FastStringWriter()
        writer.print(markup)
        return writer.buffer
    }

    private static ContentProperty propertyOf(Content content, String name) {
        ContentProperty property = content.getExtractedProperties()
        int start = 0
        int dot = name.indexOf('.')
        while (dot >= 0) {
            property = property.getChild(name.substring(start, dot))
            start = dot + 1
            dot = name.indexOf('.', start)
        }
        return property.getChild(name.substring(start))
    }

    private ContentProperty getContentProperty(String name) {
        Content content = (Content) request.getAttribute(WebAppContext.CONTENT_KEY)
        return content != null && name ? propertyOf(content, name) : null
    }

    /**
     * Used to retrieve a property of the decorated page.<br/>
     *
     * &lt;g:pageProperty default="defaultValue" name="body.onload" /&gt;<br/>
     *
     * @emptyTag
     *
     * @attr REQUIRED name the property name
     * @attr default the default value to use if the property is null
     * @attr writeEntireProperty if true, writes the property in the form 'foo = "bar"', otherwise renders 'bar'
     */
    def pageProperty(Map attrs) {
        if (!attrs.name) {
            throwTagError('Tag [pageProperty] is missing required attribute [name]')
        }
        String propertyName = attrs.name as String
        ContentProperty contentProperty = getContentProperty(propertyName)
        def propertyValue = contentProperty?.hasValue() ? contentProperty.getValue() : attrs.'default' ?: null

        if (propertyValue) {
            if (attrs.writeEntireProperty) {
                out << ' '
                out << propertyName.substring(propertyName.lastIndexOf('.') + 1)
                out << '="'
                out << propertyValue
                out << '"'
            } else {
                out << propertyValue
            }
        }
    }

    /**
     * Invokes the body of this tag if the page property exists:<br/>
     *
     * &lt;g:ifPageProperty name="meta.index"&gt;body to invoke&lt;/g:ifPageProperty&gt;<br/>
     *
     * or it equals a certain value:<br/>
     *
     * &lt;g:ifPageProperty name="meta.index" equals="blah"&gt;body to invoke&lt;/g:ifPageProperty&gt;
     *
     * @attr name REQUIRED the property name
     * @attr equals optional value to test against
     */
    def ifPageProperty(Map attrs, Closure body) {
        if (!attrs.name) {
            return
        }
        List names = ((attrs.name instanceof List) ? (List) attrs.name : [attrs.name])

        def invokeBody = true
        for (int i = 0; i < names.size(); i++) {
            def propertyValue = getContentProperty(names[i] as String)?.getValue()
            if (propertyValue) {
                if (attrs.containsKey('equals')) {
                    if (attrs.equals instanceof List) {
                        invokeBody = ((List) attrs.equals)[i] == propertyValue
                    } else {
                        invokeBody = attrs.equals == propertyValue
                    }
                }
            } else {
                invokeBody = false
                break
            }
        }
        if (invokeBody && body instanceof Closure) {
            out << body.call()
        }
    }

    // layoutTitle/layoutHead/layoutBody inline-expand at tag-render time.
    // This avoids emitting <sitemesh:write> placeholders that would otherwise
    // require a second HTML parse of the layout output to expand. The
    // property is pulled directly from the Content being merged (set on the
    // request under WebAppContext.CONTENT_KEY by WebAppContext.decorate).
    def layoutTitle(Map attrs) {
        ContentProperty titleProp = getContentProperty('title')
        String defaultValue = attrs.default?.toString() ?: ''
        if (titleProp?.hasValue()) {
            titleProp.writeValueTo(out)
        } else if (defaultValue) {
            out << defaultValue
        }
    }

    def layoutHead(Map attrs, Closure body) {
        Content source = (Content) request.getAttribute(WebAppContext.CONTENT_KEY)
        ContentProperty headProp = source?.extractedProperties?.getChild('head')
        if (headProp?.hasValue()) {
            headProp.writeValueTo(out)
            // Forwarded markup does not run the layout's captureMeta tags again.
            def target = request.getAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE)
            if (target instanceof Sitemesh3CapturedPage && !target.is(source)) {
                target.copyHeadMetadata(source)
            }
        } else if (body) {
            out << body.call()
        }
    }

    def layoutBody(Map attrs, Closure body) {
        ContentProperty bodyProp = getContentProperty('body')
        if (bodyProp?.hasValue()) {
            bodyProp.writeValueTo(out)
        } else if (body) {
            out << body.call()
        }
    }

    def content(Map attrs, Closure body) {
        Encoder htmlEncoder = codecLookup?.lookupEncoder('HTML')
        out << '<content tag="'
        out << (htmlEncoder != null ? htmlEncoder.encode(attrs.tag) : attrs.tag)
        out << '">'
        out << body.call()
        out << '</content>'
    }
}
