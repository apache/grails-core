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
package grails.views.mvc

import groovy.transform.CompileStatic

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Weigher

import org.springframework.beans.BeanUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.web.servlet.LocaleResolver
import org.springframework.web.servlet.View

import grails.config.Config
import grails.core.support.GrailsConfigurationAware
import grails.views.ResolvableGroovyTemplateEngine
import grails.views.TemplateResolver
import grails.views.WritableScriptTemplate
import grails.views.resolve.TemplateResolverUtils
import grails.web.http.HttpHeaders
import grails.web.mapping.LinkGenerator
import grails.web.mime.MimeType

/**
 * Spring's default view resolving mechanism only accepts the view name and locale, this forces you to code around its limitations when you want to add intelligent features such as
 * version and mime type awareness.
 *
 * This aims to fix that whilst reducing complexity
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@CompileStatic
class SmartViewResolver implements GrailsConfigurationAware {

    public static final String OBJECT_TEMPLATE_NAME = '/object/_object'

    private static final String[] NO_QUALIFIERS = new String[0]

    /**
     * The most characters the lookups that found no template keep, as a request gives parts of what is looked up, such
     * as the version it accepts.
     */
    private static final long MAX_MISSING_VIEW_CHARACTERS = 128 * 1024

    ResolvableGroovyTemplateEngine templateEngine

    Class<? extends GenericGroovyTemplateView> viewClass = GenericGroovyTemplateView
    String contentType
    String suffix = ''

    @Autowired
    LocaleResolver localeResolver

    Config configuration

    final View objectView

    void setLinkGenerator(LinkGenerator linkGenerator) {
        templateEngine.linkGenerator = linkGenerator
    }

    private Cache<String, GenericGroovyTemplateView> viewCache  = Caffeine.newBuilder()
            .maximumSize(150)
            .build()

    /**
     * The lookups that found no template, each by URL, locale and qualifiers, which decide what the resolver finds. They
     * are apart from the views that were found, so that they do not evict them.
     */
    private final Cache<List<Object>, Boolean> missingViews = Caffeine.newBuilder()
            .maximumWeight(MAX_MISSING_VIEW_CHARACTERS)
            .weigher(new MissingViewWeigher())
            .build()

    private GenericGroovyTemplateView getViewCacheWithDefault(String key) {
        viewCache.get(key) { k ->
            viewCacheWithPath(k)
        }
    }

    private GenericGroovyTemplateView viewCacheWithPath(String path) {
        GenericGroovyTemplateView view = BeanUtils.instantiateClass(viewClass)
        String contentType = getContentType()
        if (contentType != null) {
            view.contentType = contentType
        }

        view.url = path
        view.templateEngine = getTemplateEngine()
        view.localeResolver = getLocaleResolver()
        view.configuration = getConfiguration()
        return view
    }

    SmartViewResolver(ResolvableGroovyTemplateEngine templateEngine) {
        this(templateEngine, '', null)
    }

    SmartViewResolver(ResolvableGroovyTemplateEngine templateEngine, String suffix, String contentType) {
        this.suffix = suffix
        this.contentType = contentType
        this.templateEngine = templateEngine
        this.objectView = resolveView(OBJECT_TEMPLATE_NAME, Locale.ENGLISH)
    }

    View resolveView(String viewName, Locale locale) {
        String url = "${viewName}${suffix}"

        View v = viewCache.getIfPresent(url)
        if (v == null) {
            return findView(url, locale, NO_QUALIFIERS)
        }
        return v
    }

    View resolveView(String viewName, HttpServletRequest request, HttpServletResponse response) {
        String url = "${viewName}${suffix}"
        View v = viewCache.getIfPresent(url)
        if (v == null) {
            Locale locale = localeResolver != null ? localeResolver.resolveLocale(request) : null
            if (locale == null) {
                locale = request.locale
            }
            return findView(url, locale, toNames(buildQualifiers(request, response)))
        }
        return v
    }

    /**
     * The view of a URL that is not among the views found so far. Where the engine caches templates and does not reload
     * them, a lookup that found none is not repeated.
     */
    private View findView(String url, Locale locale, String[] qualifiers) {
        List<Object> lookup = null
        if (templateEngine.shouldCache && !templateEngine.enableReloading) {
            lookup = new ArrayList<Object>(qualifiers.length + 2)
            lookup.add(url)
            // Locales with the same language tag can have different template filenames.
            lookup.add(locale)
            Collections.addAll(lookup, qualifiers)
            if (missingViews.getIfPresent(lookup) != null) {
                return null
            }
        }
        if (resolveTemplate(url, locale, qualifiers) != null) {
            return getViewCacheWithDefault(url)
        }
        if (lookup != null) {
            missingViews.put(lookup, Boolean.TRUE)
        }
        return null
    }

    private static String[] toNames(List qualifiers) {
        if (qualifiers.isEmpty()) {
            return NO_QUALIFIERS
        }
        String[] names = new String[qualifiers.size()]
        int i = 0
        for (Object qualifier : qualifiers) {
            names[i++] = qualifier?.toString()
        }
        return names
    }

    View resolveView(Class type, HttpServletRequest request, HttpServletResponse response) {
        View v = resolveView(TemplateResolverUtils.fullTemplateNameForClass(type), request, response)
        if (v == null) {
            v = resolveView(TemplateResolverUtils.shortTemplateNameForClass(type), request, response)
        }
        return v != null ? v : objectView
    }

    View resolveView(Class type, Locale locale) {
        View v = resolveView(TemplateResolverUtils.fullTemplateNameForClass(type), locale)
        if (v == null) {
            v = resolveView(TemplateResolverUtils.shortTemplateNameForClass(type), locale)
        }
        return v != null ? v : objectView
    }

    /**
     * The qualifiers that scope the view of a request: the extension of the response's MIME type and the version the
     * request accepts.
     *
     * @return the qualifiers, a new list a subclass may add to
     */
    protected List buildQualifiers(HttpServletRequest request, HttpServletResponse response) {
        String version = request.getHeader(HttpHeaders.ACCEPT_VERSION)
        MimeType mimeType = response.getMimeType()
        boolean hasMimeType = mimeType != null && mimeType != MimeType.ALL
        if (!hasMimeType && version == null) {
            // a capacity of zero allocates no backing array until a subclass adds to the list
            return new ArrayList<String>(0)
        }
        List<String> qualifiers = new ArrayList<String>(2)
        if (hasMimeType) {
            qualifiers.add(mimeType.extension)
        }
        if (version != null) {
            qualifiers.add(version)
        }
        qualifiers
    }

    WritableScriptTemplate resolveTemplate(Class type, Locale locale, String...qualifiers) {
        templateEngine.resolveTemplate(type, locale, qualifiers)
    }

    WritableScriptTemplate resolveTemplate(String path) {
        templateEngine.resolveTemplate(path)
    }

    WritableScriptTemplate resolveTemplate(String path, Locale locale, String...qualifiers) {
        templateEngine.resolveTemplate(path, locale, qualifiers)
    }

    void setTemplateResolver(TemplateResolver templateResolver) {
        templateEngine.setTemplateResolver(templateResolver)
        missingViews.invalidateAll()
    }

    @CompileStatic
    private static final class MissingViewWeigher implements Weigher<List<Object>, Boolean> {

        @Override
        int weigh(List<Object> lookup, Boolean missing) {
            int characters = 0
            for (Object part : lookup) {
                String value = part instanceof Locale ? part.toLanguageTag() : (String) part
                characters += value != null ? value.length() : 0
            }
            return characters
        }
    }
}
