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

import org.codehaus.groovy.runtime.GStringImpl
import org.codehaus.groovy.runtime.InvokerHelper

import jakarta.servlet.http.HttpServletRequest

import org.springframework.beans.factory.InitializingBean
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.web.servlet.support.RequestDataValueProcessor

import grails.artefact.TagLibrary
import grails.compiler.GrailsCompileStatic
import grails.config.Settings
import grails.core.GrailsApplication
import grails.core.support.GrailsApplicationAware
import grails.gsp.TagLib
import grails.plugins.GrailsPluginManager
import grails.util.GrailsStringUtils
import grails.util.Metadata
import grails.web.http.ContentSecurityPolicyNonce
import grails.web.mapping.LinkGenerator
import grails.web.mapping.UrlMappingsHolder
import org.grails.buffer.GrailsPrintWriter
import org.grails.encoder.CodecLookup
import org.grails.encoder.Encoder
import org.grails.taglib.TagOutput
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * The base application tag library for Grails many of which take inspiration from Rails helpers (thanks guys! :)
 * This tag library tends to get extended by others as tags within here can be re-used in said libraries
 *
 * @author Graeme Rocher
 */
@TagLib
class ApplicationTagLib implements ApplicationContextAware, InitializingBean, GrailsApplicationAware, TagLibrary {

    static returnObjectForTags = ['createLink', 'resource', 'createLinkTo', 'cookie', 'header', 'cspNonce', 'img', 'join', 'meta', 'set', 'applyCodec']

    ApplicationContext applicationContext
    GrailsPluginManager pluginManager
    GrailsApplication grailsApplication
    UrlMappingsHolder grailsUrlMappingsHolder

    @Autowired
    LinkGenerator linkGenerator

    RequestDataValueProcessor requestDataValueProcessor
    CodecLookup codecLookup

    static final SCOPES = [page: 'pageScope',
                           application: 'servletContext',
                           request: 'request',
                           session: 'session',
                           flash: 'flash']

    boolean useJsessionId = false
    boolean hasResourceProcessor = false

    String flashMessagesMessageClass = 'alert alert-success alert-dismissible fade show'
    String flashMessagesMessageIcon = 'bi bi-check-circle me-2'
    String flashMessagesErrorClass = 'alert alert-danger alert-dismissible fade show'
    String flashMessagesErrorIcon = 'bi bi-exclamation-triangle me-2'
    String flashMessagesWarningClass = 'alert alert-warning alert-dismissible fade show'
    String flashMessagesWarningIcon = 'bi bi-exclamation-circle me-2'
    String flashMessagesRole = 'alert'
    boolean flashMessagesDismissible = true

    void afterPropertiesSet() {
        def config = grailsApplication.config

        useJsessionId = config.getProperty(Settings.GRAILS_VIEWS_ENABLE_JSESSIONID, Boolean, false)
        hasResourceProcessor = applicationContext.containsBean('grailsResourceProcessor')

        flashMessagesMessageClass = config.getProperty(Settings.VIEWS_GSP_FLASH_MESSAGES_MESSAGE_CLASS, String, flashMessagesMessageClass)
        flashMessagesMessageIcon = config.getProperty(Settings.VIEWS_GSP_FLASH_MESSAGES_MESSAGE_ICON, String, flashMessagesMessageIcon)
        flashMessagesErrorClass = config.getProperty(Settings.VIEWS_GSP_FLASH_MESSAGES_ERROR_CLASS, String, flashMessagesErrorClass)
        flashMessagesErrorIcon = config.getProperty(Settings.VIEWS_GSP_FLASH_MESSAGES_ERROR_ICON, String, flashMessagesErrorIcon)
        flashMessagesWarningClass = config.getProperty(Settings.VIEWS_GSP_FLASH_MESSAGES_WARNING_CLASS, String, flashMessagesWarningClass)
        flashMessagesWarningIcon = config.getProperty(Settings.VIEWS_GSP_FLASH_MESSAGES_WARNING_ICON, String, flashMessagesWarningIcon)
        flashMessagesRole = config.getProperty(Settings.VIEWS_GSP_FLASH_MESSAGES_ROLE, String, flashMessagesRole)
        flashMessagesDismissible = config.getProperty(Settings.VIEWS_GSP_FLASH_MESSAGES_DISMISSIBLE, Boolean, flashMessagesDismissible)

        if (applicationContext.containsBean('requestDataValueProcessor')) {
            requestDataValueProcessor = applicationContext.getBean('requestDataValueProcessor', RequestDataValueProcessor)
        }
    }

    /**
     * Obtains the value of a cookie.
     *
     * @emptyTag
     *
     * @attr name REQUIRED the cookie name
     */
    def cookie(Map attrs) {
        request.cookies.find { it.name == attrs.name }?.value
    }

    /**
     * Renders the specified request header value.
     *
     * @emptyTag
     *
     * @attr name REQUIRED the header name
     */
    def header(Map attrs) {
        attrs.name ? request.getHeader(attrs.name) : null
    }

    /**
     * Renders the nonce of the request's Content-Security-Policy, for the nonce attribute of an inline script or
     * style, or nothing when the request carries none.
     *
     * @emptyTag
     */
    def cspNonce(Map attrs) {
        ContentSecurityPolicyNonce.nonceOf(request)
    }

    /**
     * Sets a variable in the pageContext or the specified scope.
     * The value can be specified directly or can be a bean retrieved from the applicationContext.
     *
     * @attr var REQUIRED the variable name
     * @attr value the variable value; if not specified uses the rendered body
     * @attr bean the name or the type of a bean in the applicationContext; the type can be an interface or superclass
     * @attr scope the scope name; defaults to pageScope
     */
    def set(Map attrs, Closure body) {
        def var = attrs.var
        if (!var) throw new IllegalArgumentException('[var] attribute must be specified to for <g:set>!')

        def scope = attrs.scope ? SCOPES[attrs.scope] : 'pageScope'
        if (!scope) throw new IllegalArgumentException('Invalid [scope] attribute for tag <g:set>!')

        def value
        if (attrs.bean) {
            value = applicationContext.getBean(attrs.bean)
        } else {
            value = attrs.value
            def containsValue = attrs.containsKey('value')
            if (!containsValue && body) value = body()
        }

        this."$scope"."$var" = value
        null
    }

    /**
     * Creates a link to a resource, generally used as a method rather than a tag.<br/>
     *
     * eg. &lt;link type="text/css" href="${resource(dir:'css',file:'main.css')}" /&gt;
     *
     * @emptyTag
     *
     * @attr base Sets the prefix to be added to the link target address, typically an absolute server URL. This overrides the behaviour of the absolute property, if both are specified.x≈
     * @attr contextPath the context path to use (relative to the application context path). Defaults to "" or path to the plugin for a plugin view or template.
     * @attr dir the name of the directory within the grails app to link to
     * @attr file the name of the file within the grails app to link to
     * @attr absolute If set to "true" will prefix the link target address with the value of the grails.serverURL property from Config, or http://localhost:&lt;port&gt; if no value in Config and not running in production.
     * @attr plugin The plugin to look for the resource in
     */
    def resource(Map attrs) {
        if (!attrs.pluginContextPath && pageScope.pluginContextPath) {
            attrs.pluginContextPath = pageScope.pluginContextPath
        }
        // Use resources plugin if present, but only if file is specified - resources require files
        // But users often need to link to a folder just using dir
        def url = (hasResourceProcessor && attrs.file) ? r.resource(attrs) : linkGenerator.resource(attrs)

        return url ? processedUrl("$url", request) : url
    }

    /**
     * Render an img tag with src set to a static resource
     * @attr dir Optional name of resource directory, defaults to "images"
     * @attr file Name of resource file (optional if uri specified)
     * @attr plugin Optional the name of the grails plugin if the resource is not part of the application
     * @attr uri Optional app-relative URI path of the resource if not using dir/file attributes - only if Resources plugin is in use
     */
    def img(Map attrs) {
        if (!attrs.uri && !attrs.dir) {
            attrs.dir = 'images'
        }
        if (hasResourceProcessor) {
            return r.img(attrs)
        }

        def uri = attrs.uri ? processedUrl(attrs.uri, request) : resource(attrs)

        def excludes = ['dir', 'uri', 'file', 'plugin']
        def attrsAsString = attributesToString(attrs.findAll { !(it.key in excludes) }, lookupHtmlEncoder())
        def imgSrc = uri.encodeAsHTML()
        return "<img src=\"${imgSrc}\"${attrsAsString} />"
    }

    /**
     * General linking to controllers, actions etc. Examples:<br/>
     *
     * &lt;g:link action="myaction"&gt;link 1&lt;/gr:link&gt;<br/>
     * &lt;g:link controller="myctrl" action="myaction"&gt;link 2&lt;/gr:link&gt;<br/>
     *
     * @attr action The name of the action to use in the link, if not specified the default action will be linked
     * @attr controller The name of the controller to use in the link, if not specified the current controller will be linked
     * @attr namespace The namespace of the controller to use in the link
     * @attr plugin The name of the plugin which provides the controller
     * @attr id The id to use in the link
     * @attr fragment The link fragment (often called anchor tag) to use
     * @attr mapping The named URL mapping to use to rewrite the link
     * @attr method The HTTP method specified in the corresponding URL mapping
     * @attr params A map containing URL query parameters for the link
     * @attr url A map containing the action, controller, id etc.
     * @attr uri A string for a relative path in the running app.
     * @attr relativeUri Used to specify a uri relative to the current path.
     * @attr absolute If set to "true" will prefix the link target address with the value of the grails.serverURL property from Config, or http://localhost:&lt;port&gt; if no value in Config and not running in production.
     * @attr base Sets the prefix to be added to the link target address, typically an absolute server URL. This overrides the behaviour of the absolute property, if both are specified.
     * @attr event Webflow _eventId parameter
     * @attr elementId DOM element id
     */
    Closure link = { attrs, body ->
        writeLinkTag((Map) attrs, (Closure) body)
    }

    // Protected rather than private, as the closure above does not find a private method when the tag library is a subclass
    @GrailsCompileStatic
    protected GrailsPrintWriter writeLinkTag(Map attrs, Closure body) {
        GrailsPrintWriter writer = getOut()
        Encoder htmlEncoder = lookupHtmlEncoder()
        Object elementId = attrs.remove('elementId')
        Object params = attrs.get(LinkGenerator.ATTRIBUTE_PARAMS)
        // The params of a <link:mappingName> tag hold all of its attributes, so its HTML attributes are in an entry of them
        Map linkAttrs = null
        if (params instanceof Map && ((Map) params).containsKey('attrs')) {
            linkAttrs = (Map) ((Map) params).remove('attrs')
        }
        writer << '<a href="'
        writer << encodeAsHtml(htmlEncoder, createLink(attrs))
        writer << '"'
        if (elementId) {
            writer << " id=\"${elementId}\""
        }
        for (Object attribute : attrs.entrySet()) {
            Map.Entry entry = (Map.Entry) attribute
            if (!LinkGenerator.LINK_ATTRIBUTES.contains(entry.key)) {
                writeLinkAttribute(writer, htmlEncoder, entry)
            }
        }
        if (linkAttrs != null) {
            for (Object attribute : linkAttrs.entrySet()) {
                writeLinkAttribute(writer, htmlEncoder, (Map.Entry) attribute)
            }
        }
        writer << '>'
        TagOutput.writeBody(writer, body)
        writer << '</a>'
    }

    @GrailsCompileStatic
    private static void writeLinkAttribute(GrailsPrintWriter writer, Encoder htmlEncoder, Map.Entry attribute) {
        writer << ' '
        writer << attribute.key
        writer << '="'
        writer << encodeAsHtml(htmlEncoder, attribute.value)
        writer << '"'
    }

    @GrailsCompileStatic
    private Encoder lookupHtmlEncoder() {
        codecLookup?.lookupEncoder('HTML')
    }

    /**
     * Encodes a value as {@code encodeAsHTML()} does, using the HTML encoder directly for standard value types
     * and falling back to dynamic {@code encodeAsHTML()} dispatch for custom types or when no encoder is available.
     */
    @GrailsCompileStatic
    private static Object encodeAsHtml(Encoder htmlEncoder, Object value) {
        if (value == null) {
            return null
        }
        if (htmlEncoder != null && isStandardHtmlEncodeType(value.getClass())) {
            return htmlEncoder.encode(value)
        }
        InvokerHelper.invokeMethod(value, 'encodeAsHTML', null)
    }

    @GrailsCompileStatic
    private static boolean isStandardHtmlEncodeType(Class<?> clazz) {
        clazz == String ||
                clazz == GStringImpl ||
                clazz == StringBuilder ||
                clazz == StringBuffer ||
                clazz == Integer ||
                clazz == Long ||
                clazz == Double ||
                clazz == Float ||
                clazz == Short ||
                clazz == Byte ||
                clazz == BigDecimal ||
                clazz == BigInteger ||
                clazz == Boolean ||
                clazz == Character
    }

    @GrailsCompileStatic
    static String attrsToString(Map attrs) {
        ApplicationContext context = GrailsWebRequest.lookup()?.applicationContext
        CodecLookup lookup = context?.containsBean('codecLookup') ? context.getBean('codecLookup', CodecLookup) : null
        attributesToString(attrs, lookup?.lookupEncoder('HTML'))
    }

    @GrailsCompileStatic
    private static String attributesToString(Map attrs, Encoder htmlEncoder) {
        if (!attrs) {
            return ''
        }
        // Output any remaining user-specified attributes
        StringBuilder sb = new StringBuilder()
        for (Object attribute : attrs.entrySet()) {
            Map.Entry entry = (Map.Entry) attribute
            if (entry.value != null) {
                sb.append(' ')
                sb.append(entry.key)
                sb.append('="')
                sb.append(encodeAsHtml(htmlEncoder, String.valueOf(entry.value)))
                sb.append('"')
            }
        }
        return sb.toString()
    }

    static LINK_WRITERS = [
            js: { url, constants, attrs ->
                return "<script src=\"${url}\"${getAttributesToRender(constants, attrs)}></script>"
            },

            link: { url, constants, attrs ->
                return "<link href=\"${url}\"${getAttributesToRender(constants, attrs)}/>"
            }
    ]

    static getAttributesToRender(constants, attrs) {
        StringBuilder sb = new StringBuilder()
        if (constants) {
            sb.append(attrsToString(constants))
        }
        if (attrs) {
            sb.append(attrsToString(attrs))
        }
        return sb.toString()
    }

    static SUPPORTED_TYPES = [
            css: [type: 'text/css', rel: 'stylesheet', media: 'screen, projection'],
            js: [type: 'text/javascript', writer: 'js'],

            gif: [rel: 'shortcut icon'],
            jpg: [rel: 'shortcut icon'],
            png: [rel: 'shortcut icon'],
            ico: [rel: 'shortcut icon'],
            appleicon: [rel: 'apple-touch-icon']

            // @todo add feed link types here too
    ]

    /**
     * Render the appropriate kind of external link for use in <head> based on the type of the URI.
     * For JS will render <script> tags, for CSS will render <link> with the correct rel, and so on for icons.
     * @attr uri
     * @attr dir
     * @attr file
     * @attr plugin
     * @attr type
     */
    def external(Map attrs) {
        if (!attrs.uri) {
            attrs.uri = resource(attrs).toString()
        }
        renderResourceLink(attrs)
    }

    /**
     *
     * @attr uri
     * @attr type
     */
    private renderResourceLink(attrs) {
        def uri = attrs.remove('uri')
        def type = attrs.remove('type')
        if (!type) {
            type = GrailsStringUtils.getFilenameExtension(uri)
        }

        def typeInfo = SUPPORTED_TYPES[type]?.clone()
        if (!typeInfo) {
            throwTagError("I can't work out the type of ${uri} with type [${type}]. Please check the URL, resource definition or specify [type] attribute")
        }

        def writerName = typeInfo.remove('writer')
        def writer = LINK_WRITERS[writerName ?: 'link']

        // Allow attrs to overwrite any constants
        attrs.each { typeInfo.remove(it.key) }

        out << writer(processedUrl(uri, request).encodeAsHTML(), typeInfo, attrs)
        out << '\r\n'
    }

    /**
     * Creates a grails application link from a set of attributes. This
     * link can then be included in links, ajax calls etc. Generally used as a method call
     * rather than a tag eg.<br/>
     *
     * &lt;a href="${createLink(action:'list')}"&gt;List&lt;/a&gt;
     *
     * @emptyTag
     *
     * @attr controller The name of the controller to use in the link, if not specified the current controller will be linked
     * @attr action The name of the action to use in the link, if not specified the default action will be linked
     * @attr uri relative URI
     * @attr url A map containing the action, controller, id etc.
     * @attr base Sets the prefix to be added to the link target address, typically an absolute server URL. This overrides the behaviour of the absolute property, if both are specified.
     * @attr absolute If set to "true" will prefix the link target address with the value of the grails.serverURL property from Config, or http://localhost:&lt;port&gt; if no value in Config and not running in production.
     * @attr id The id to use in the link
     * @attr fragment The link fragment (often called anchor tag) to use
     * @attr params A map containing URL query parameters
     * @attr mapping The named URL mapping to use to rewrite the link
     * @attr event Webflow _eventId parameter
     */
    @GrailsCompileStatic
    def createLink(Map attrs) {
        return doCreateLink(attrs instanceof Map ? (Map) attrs : Collections.emptyMap())
    }

    @GrailsCompileStatic
    private String doCreateLink(Map attrs) {
        Map urlAttrs = attrs
        if (attrs.url instanceof Map) {
            urlAttrs = (Map) attrs.url
        }
        HttpServletRequest req = getRequest()
        def flowExecutionKey = req.getAttribute('flowExecutionKey')
        if (flowExecutionKey) {
            if (attrs.controller == null && attrs.action == null && attrs.url == null && attrs.uri == null) {
                urlAttrs[LinkGenerator.ATTRIBUTE_ACTION] = GrailsWebRequest.lookup().actionName
            }
        }
        if (urlAttrs.event) {
            Map params = urlAttrs.params && urlAttrs.params instanceof Map ? (Map) urlAttrs.params : [:]
            params.'_eventId' = urlAttrs.remove('event')
            urlAttrs.params = params
        }

        String generatedLink = linkGenerator.link(urlAttrs, req.getAttribute('characterEncoding')?.toString())
        generatedLink = processedUrl(generatedLink, req)

        return useJsessionId ? getResponse().encodeURL(generatedLink) : generatedLink
    }

    /**
     * Helper method for creating tags called like:<br/>
     * <pre>
     *    withTag(name:'script',attrs:[type:'text/javascript']) {
     *    ...
     *    }
     * </pre>
     * @attr name REQUIRED the tag name
     * @attr attrs tag attributes
     */
    def withTag(Map attrs, Closure body) {
        def writer = out
        writer << "<${attrs.name}"
        attrs.attrs?.each { k, v ->
            if (!v) return
            if (v instanceof Closure) {
                writer << " $k=\""
                v()
                writer << '"'
            } else {
                writer << " $k=\"${v.encodeAsHTML()}\""
            }
        }
        writer << '>'
        TagOutput.writeBody(writer, body)
        writer << "</${attrs.name}>"
    }

    /**
     * Uses the Groovy JDK join method to concatenate the toString() representation of each item
     * in this collection with the given separator.
     *
     * @emptyTag
     *
     * @attr REQUIRED in The collection to iterate over
     * @attr delimiter The value of the delimiter to use during the join. If no delimiter is specified then ", " (a comma followed by a space) will be used as the delimiter.
     */
    def join(Map attrs) {
        def collection = attrs.'in'
        if (collection == null) {
            throwTagError('Tag ["join"] missing required attribute ["in"]')
        }

        def delimiter = attrs.delimiter == null ? ', ' : attrs.delimiter
        return collection.join(delimiter)
    }

    /**
     * Output application metadata that is loaded from application.yml and grails.build.info if it is present.
     *
     * @emptyTag
     *
     * @attr name REQUIRED the metadata key
     */
    def meta(Map attrs) {
        if (!attrs.name) {
            throwTagError('Tag ["meta"] missing required attribute ["name"]')
        }
        return Metadata.current.getOrDefault(attrs.name, null)
    }

    /**
     * Filters the url through the RequestDataValueProcessor bean if it is registered.
     */
    @GrailsCompileStatic
    private String processedUrl(String link, HttpServletRequest request) {
        if (requestDataValueProcessor == null) {
            return link
        }

        return requestDataValueProcessor.processUrl(request, link)
    }

    def applyCodec(Map attrs, Closure body) {
        // encoding is handled in GroovyPage.invokeTag and GroovyPage.captureTagOutput
        body()
    }

    /**
     * Renders flash.message, flash.error, and flash.warning as Bootstrap alert divs.
     * Automatically skips rendering if already called during this request, preventing
     * duplicate display when used in both pages and layouts.
     *
     * @emptyTag
     *
     * @attr messageClass CSS class for flash.message alerts (default: 'alert alert-success alert-dismissible fade show')
     * @attr messageIcon Icon class for flash.message alerts (default: 'bi bi-check-circle me-2')
     * @attr errorClass CSS class for flash.error alerts (default: 'alert alert-danger alert-dismissible fade show')
     * @attr errorIcon Icon class for flash.error alerts (default: 'bi bi-exclamation-triangle me-2')
     * @attr warningClass CSS class for flash.warning alerts (default: 'alert alert-warning alert-dismissible fade show')
     * @attr warningIcon Icon class for flash.warning alerts (default: 'bi bi-exclamation-circle me-2')
     * @attr role ARIA role for alert divs (default: 'alert')
     * @attr dismissible Whether to show a close button (default: true)
     */
    def flashMessages(Map attrs) {
        if (request.getAttribute('_flashRendered')) {
            return
        }

        boolean rendered = false
        boolean dismissible = attrs.dismissible != null ? attrs.dismissible.toString().toBoolean() : flashMessagesDismissible
        String role = attrs.role ?: flashMessagesRole

        if (flash.message) {
            renderFlashAlert(
                    (attrs.messageClass ?: flashMessagesMessageClass) as String,
                    (attrs.messageIcon ?: flashMessagesMessageIcon) as String,
                    flash.message, dismissible, role)
            rendered = true
        }

        if (flash.error) {
            renderFlashAlert(
                    (attrs.errorClass ?: flashMessagesErrorClass) as String,
                    (attrs.errorIcon ?: flashMessagesErrorIcon) as String,
                    flash.error, dismissible, role)
            rendered = true
        }

        if (flash.warning) {
            renderFlashAlert(
                    (attrs.warningClass ?: flashMessagesWarningClass) as String,
                    (attrs.warningIcon ?: flashMessagesWarningIcon) as String,
                    flash.warning, dismissible, role)
            rendered = true
        }

        if (rendered) {
            request.setAttribute('_flashRendered', true)
        }
    }

    private void renderFlashAlert(String cssClass, String icon, Object message, boolean dismissible, String role) {
        out << "<div class=\"${cssClass}\" role=\"${role}\">"
        out << "<i class=\"${icon}\"></i>"
        out << message.toString().encodeAsHTML()
        if (dismissible) {
            out << '<button type="button" class="btn-close" data-bs-dismiss="alert" aria-label="Close"></button>'
        }
        out << '</div>'
    }
}
