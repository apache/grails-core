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
package grails.plugin.cache

import groovy.transform.CompileDynamic
import groovy.transform.Memoized
import groovy.util.logging.Slf4j
import org.codehaus.groovy.runtime.NullObject

import org.springframework.cache.Cache
import org.springframework.web.context.request.RequestContextHolder

import grails.compiler.GrailsCompileStatic
import grails.plugin.cache.util.ClassUtils
import org.grails.buffer.StreamCharBuffer
import org.grails.gsp.GroovyPageTemplate
import org.grails.plugin.cache.GrailsCacheManager
import org.grails.taglib.TagBodyClosure
import org.grails.taglib.TagOutput
import org.grails.web.gsp.GroovyPagesTemplateRenderer
import org.grails.web.servlet.mvc.GrailsWebRequest

@Slf4j
@GrailsCompileStatic
class CacheTagLib {

    static namespace = 'cache'

    GrailsCacheManager grailsCacheManager
    GroovyPagesTemplateRenderer groovyPagesTemplateRenderer

    /**
     * Renders a block of markup and caches the result so the next time the same block
     * is rendered, it does not need to be evaluated again.
     *
     * @attr key An optional cache key allowing the same block to be cached with different content
     * @attr cache Cache name ("grailsBlocksCache" is used if not specified)
     */
    def block = { Map attrs, Closure body ->
        if (!grailsCacheManager) {
            out << body.call()
            return
        }

        try {
            Cache cache = grailsCacheManager.getCache((attrs.cache ?: 'grailsBlocksCache').toString())
            String key = bodyClassName(body)
            boolean expired = false

            if (attrs.key) {
                key = key + ':' + attrs.key
            }

            if (attrs.ttl) {
                expired = honorTTL(key, toLongValue(attrs.ttl))
            }

            Cache.ValueWrapper cached = cache.get(key)
            Object content
            if (cached == null || expired) {
                content = cloneIfNecessary(body.call())
                cache.put(key, content)
            } else {
                content = cached.get()
            }

            out << content
        } catch (RuntimeException e) {
            log.error('Cache block experienced an error, ignoring cache and outputting the body content instead.', e)
            out << body.call()
        }
    }

    /**
     * Renders a GSP template and caches the result so the next time the same template
     * is rendered, it does not need to be evaluated again.
     *
     * @attr template REQUIRED The name of the template to apply
     * @attr key An optional cache key allowing the same template to be cached with different content
     * @attr contextPath the context path to use (relative to the application context path). Defaults to "" or path to the plugin for a plugin view or template.
     * @attr bean The bean to apply the template against
     * @attr model The model to apply the template against as a java.util.Map
     * @attr collection A collection of model objects to apply the template to
     * @attr var The variable name of the bean to be referenced in the template
     * @attr plugin The plugin to look for the template in
     * @attr cache Cache name ("grailsTemplatesCache" is used if not specified)
     */
    def render = { Map attrs ->
        if (!grailsCacheManager) {
            out << renderTemplate(attrs)
            return
        }

        try {
            //Make this empty string to save error later in grails gsp core
            attrs.put('plugin', attrs.plugin ?: '')

            Cache cache = grailsCacheManager.getCache((attrs.cache ?: 'grailsTemplatesCache').toString())
            String key = calculateFullKey(attrs.template as String, attrs.contextPath as String, attrs.plugin as String)
            boolean expired = false

            if (attrs.key) {
                key = key + ':' + attrs.key
            }

            if (attrs.ttl) {
                expired = honorTTL(key, toLongValue(attrs.ttl))
            }

            Cache.ValueWrapper cached = cache.get(key)
            Object content
            if (cached == null || expired) {
                content = cloneIfNecessary(renderTemplate(attrs))
                cache.put(key, content)
            } else {
                content = cached.get()
            }
            out << content
        } catch (RuntimeException e) {
            log.error('Cache render experienced an error, ignoring cache and outputting the template un-cached.', e)
            out << cloneIfNecessary(renderTemplate(attrs))
        }
    }

    @Memoized(maxCacheSize = 100)
    protected String calculateFullKey(String templateName, String contextPath, String pluginName) {
        findTemplatePageName(templateName, contextPath, pluginName)
    }

    // dynamic, because the renderer's lookup that takes the request is not part of its public API
    @CompileDynamic
    private String findTemplatePageName(String templateName, String contextPath, String pluginName) {
        GrailsWebRequest webRequest = RequestContextHolder.currentRequestAttributes()
        String uri = webRequest.attributes.getTemplateUri(templateName, webRequest.request)
        def artefact = grailsApplication.getArtefactByLogicalPropertyName('Controller', controllerName)
        def controller = grailsApplication.mainContext.getBean(artefact?.clazz?.name)

        GroovyPageTemplate t = groovyPagesTemplateRenderer.findAndCacheTemplate(
                controller, webRequest, pageScope, templateName, contextPath, pluginName, uri)
        if (!t) {
            throwTagError("Template not found for name [$templateName] and path [$uri]")
        }

        return t.metaInfo.pageClass.name
    }

    // dynamic, so that the g namespace resolves to whichever tag library provides g:render
    @CompileDynamic
    private Object renderTemplate(Map attrs) {
        g.render(attrs)
    }

    /**
     * The name of the class of the closure that holds a block's body, which keys its cached content. A body
     * that is not a tag body closure is looked up as before; the static text body of a GSP has none, so it
     * is keyed on the class that a missing closure answers with.
     */
    private static String bodyClassName(Closure body) {
        if (body instanceof TagBodyClosure) {
            return ((TagBodyClosure) body).bodyClosure.getClass().name
        }
        Object bodyClosure = body instanceof TagOutput.ConstantClosure ?
                null :
                ClassUtils.getPropertyOrFieldValue(body, 'bodyClosure')
        bodyClosure == null ? NullObject.name : bodyClosure.getClass().name
    }

    private static long toLongValue(Object value) {
        value instanceof Number ? ((Number) value).longValue() : value.toString().toLong()
    }

    protected static cloneIfNecessary(content) {
        if (content instanceof StreamCharBuffer) {
            return ((StreamCharBuffer) content).clone()
        }
        content
    }

    /**
     * updates the ttl and returns whether the content is expired
     * @param key
     * @param ttl in seconds comes form the view
     * @return boolean whether we wrote the a new ttl in or not
     */
    protected Boolean honorTTL(String key, Long ttl) {
        Cache cache = grailsCacheManager.getCache('TagLibTTLCache')
        String ttlKey = key + ':ttl'
        Long ttlInMilliseconds = ttl * 1000
        Long currentTime = System.currentTimeMillis()
        Boolean expired
        Cache.ValueWrapper valueInCache
        Long cacheInsertionTime

        try {
            valueInCache = cache.get(ttlKey)
            cacheInsertionTime = valueInCache ? toLongValue(valueInCache.get()) : 0L
            expired = valueInCache && ((currentTime - cacheInsertionTime) > ttlInMilliseconds)
        } catch (Exception e) {
            cache.put(ttlKey, currentTime)
            return true // we overwrote the cache key
        }

        if (expired || !valueInCache) {
            cache.put(ttlKey, currentTime)
        }

        return expired
    }
}
