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

package grails.plugin.scaffolding

import java.util.concurrent.ConcurrentHashMap

import groovy.transform.CompileStatic
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import org.springframework.aot.AotDetector
import org.springframework.context.ResourceLoaderAware
import org.springframework.core.NativeDetector
import org.springframework.core.io.ByteArrayResource
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.core.io.ResourceLoader
import org.springframework.core.io.UrlResource
import org.springframework.web.servlet.View
import org.springframework.web.servlet.view.InternalResourceView

import grails.codegen.model.ModelBuilder
import grails.core.GrailsControllerClass
import grails.io.IOUtils
import grails.plugin.scaffolding.annotation.Scaffold
import grails.util.BuildSettings
import grails.util.Environment
import org.apache.grails.scaffolding.ScaffoldedPages
import org.grails.gsp.io.GroovyPageScriptSource
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.servlet.view.GroovyPageView
import org.grails.web.servlet.view.GroovyPageViewResolver
import org.grails.web.util.GrailsApplicationAttributes
import org.grails.web.util.WebUtils

/**
 * @author Graeme Rocher
 * @since 3.1
 */
@CompileStatic
class ScaffoldingViewResolver extends GroovyPageViewResolver implements ResourceLoaderAware, ModelBuilder {

    final Class templateOverridePluginDescriptor

    ScaffoldingViewResolver() {
        this.templateOverridePluginDescriptor = null
    }

    /**
     * This constructor allows a plugin to override the default templates provided by the Scaffolding
     * plugin.  The plugin that contains the template override should be configured to load AFTER the
     * scaffolding plugin.  An example implementation follows:
     *
     * <pre>
     * {@code
     * def loadAfter = ['scaffolding']
     * }
     * </pre>
     * ...
     * <pre>
     * {@code
     * @Override
     * Closure doWithSpring() { { ->
     *    jspViewResolver(ScaffoldingViewResolver, this.class) { bean ->
     *        bean.lazyInit = true
     *        bean.parent = "abstractViewResolver"
     *    }
     * }}
     * </pre>
     *
     * A resolver registered this way, by class, follows the application's
     * {@code grails.scaffolding.enableNamespaceViewDefaults} when the application sets it, unless
     * its definition sets {@code enableNamespaceViewDefaults} itself. A resolver the plugin builds
     * itself, in a {@code @Bean} method or a {@code BeanRegistrar}'s supplier, keeps the value it
     * is built with; to follow the setting, it reads the setting and passes it to
     * {@link #setEnableNamespaceViewDefaults(boolean)}.
     *
     * @param templateOverridePluginDescriptor
     */
    ScaffoldingViewResolver(Class templateOverridePluginDescriptor) {
        this.templateOverridePluginDescriptor = templateOverridePluginDescriptor
    }

    private static final Logger LOG = LoggerFactory.getLogger(ScaffoldingViewResolver)

    private static final Object NULL_SCAFFOLD_VALUE = new Object()
    private static final Object NULL_CACHE_BASE_KEY = new Object()

    ResourceLoader resourceLoader
    protected Map<String, View> generatedViewCache = new ConcurrentHashMap<>()
    protected Map<Class, Object> scaffoldValueCache = new ConcurrentHashMap<>()
    protected boolean enableReload = false
    /** The pages already reported as having no compiled page, so each is reported once. */
    protected final Set<String> reportedPages = ConcurrentHashMap.newKeySet()
    private final Object springCacheKeysLock = new Object()
    private final Map<Object, TrackedSpringCacheEntry> trackedSpringCacheKeys = new LinkedHashMap<>()
    private final Set<Object> trackedSpringCacheKeySet = ConcurrentHashMap.newKeySet()
    private final Map<Object, Set<Object>> springCacheKeysByBaseKey = new HashMap<>()
    private final ThreadLocal<Object[]> springCacheKeyCapture = new ThreadLocal<>()
    private final ThreadLocal<Object> springCacheKeyOverride = new ThreadLocal<>()
    /**
     * Whether a controller with a namespace that has no view in its namespace gets the scaffolded
     * template of its namespace, when there is one, rather than the view of the same name outside
     * the namespace. On by default since Grails 9.0; {@code grails.scaffolding.enableNamespaceViewDefaults}
     * set to {@code false} keeps the earlier resolution until Grails 10 removes the setting.
     */
    protected boolean enableNamespaceViewDefaults = true
    private boolean resolveJspViewEnabled = false

    @Override
    void setResolveJspView(boolean resolveJspView) {
        this.resolveJspViewEnabled = resolveJspView
        super.setResolveJspView(resolveJspView)
    }

    void setEnableReload(boolean enableReload) {
        this.enableReload = enableReload
    }

    void setEnableNamespaceViewDefaults(boolean enableNamespaceViewDefaults) {
        this.enableNamespaceViewDefaults = enableNamespaceViewDefaults
    }

    protected String buildCacheKey(String viewName) {
        String viewCacheKey = groovyPageLocator.resolveViewFormat(viewName)
        String currentControllerKeyPrefix = resolveCurrentControllerKeyPrefixes(viewName.startsWith('/'))
        if (currentControllerKeyPrefix != null) {
            viewCacheKey = currentControllerKeyPrefix + ':' + viewCacheKey
        }
        viewCacheKey
    }

    /**
     * Includes the current request's controller, namespace, plugin, format, and layout-resolution
     * context in Spring's inherited {@link org.springframework.web.servlet.view.AbstractCachingViewResolver}
     * cache key so enabling {@link #setCache(boolean)} cannot serve a namespaced scaffolded view to
     * another controller, a non-namespaced request, or a layout decorator lookup (or vice versa).
     */
    @Override
    protected Object getCacheKey(String viewName, Locale locale) {
        Object overridden = springCacheKeyOverride.get()
        if (overridden != null) {
            return overridden
        }
        Object baseKey = super.getCacheKey(viewName, locale)
        String formattedViewName = viewName != null && groovyPageLocator != null ?
                groovyPageLocator.resolveViewFormat(viewName) : viewName
        GrailsWebRequest webRequest = GrailsWebRequest.lookup()
        GrailsControllerClass controllerClass = webRequest?.controllerClass
        GrailsApplicationAttributes attributes = webRequest?.attributes
        HttpServletRequest request = webRequest?.request
        String pluginContextPath = (attributes != null && request != null) ?
                attributes.getPluginContextPath(request) : null
        Class<?> requestControllerClass = (attributes != null && request != null) ?
                attributes.getController(request)?.getClass() : null
        ResolvedViewCacheKey cacheKey = new ResolvedViewCacheKey(
                baseKey,
                formattedViewName,
                webRequest != null,
                pluginContextPath,
                webRequest?.controllerNamespace,
                webRequest?.controllerName,
                controllerClass?.namespace,
                controllerClass?.logicalPropertyName,
                controllerClass?.clazz,
                requestControllerClass,
                isResolvingLayout(webRequest),
                enableNamespaceViewDefaults
        )
        Object[] capture = springCacheKeyCapture.get()
        if (capture != null) {
            capture[0] = cacheKey
        }
        return cacheKey
    }

    @Override
    View resolveViewName(String viewName, Locale locale) throws Exception {
        if (!isCache()) {
            return super.resolveViewName(viewName, locale)
        }
        Object[] previousCapture = springCacheKeyCapture.get()
        Object[] capture = new Object[1]
        springCacheKeyCapture.set(capture)
        try {
            View view = super.resolveViewName(viewName, locale)
            if ((view != null || isCacheUnresolved()) && capture[0] instanceof ResolvedViewCacheKey) {
                ResolvedViewCacheKey cacheKey = (ResolvedViewCacheKey) capture[0]
                recordSpringCacheKey(viewName, locale, cacheKey.baseKey, cacheKey)
            }
            return view
        } finally {
            if (previousCapture != null) {
                springCacheKeyCapture.set(previousCapture)
            } else {
                springCacheKeyCapture.remove()
            }
        }
    }

    @Override
    void removeFromCache(String viewName, Locale locale) {
        if (!isCache()) {
            super.removeFromCache(viewName, locale)
            return
        }
        Object baseKey = super.getCacheKey(viewName, locale)
        Set<Object> trackedKeys = takeTrackedSpringCacheKeys(baseKey)
        for (Object key : trackedKeys) {
            removeSpringCacheKey(viewName, locale, key)
        }
        super.removeFromCache(viewName, locale)
    }

    private void recordSpringCacheKey(String viewName, Locale locale, Object baseKey, Object cacheKey) {
        if (trackedSpringCacheKeySet.contains(cacheKey)) {
            return
        }
        int limit = getCacheLimit()
        if (limit <= 0) {
            return
        }
        Object bucketKey = baseKey != null ? baseKey : NULL_CACHE_BASE_KEY
        List<Map.Entry<Object, TrackedSpringCacheEntry>> evicted = null
        synchronized (springCacheKeysLock) {
            if (!trackedSpringCacheKeys.containsKey(cacheKey)) {
                trackedSpringCacheKeys.put(cacheKey, new TrackedSpringCacheEntry(bucketKey, viewName, locale))
                trackedSpringCacheKeySet.add(cacheKey)
                springCacheKeysByBaseKey.computeIfAbsent(bucketKey, { new HashSet<>() }).add(cacheKey)
                while (trackedSpringCacheKeys.size() > limit) {
                    Iterator<Map.Entry<Object, TrackedSpringCacheEntry>> it = trackedSpringCacheKeys.entrySet().iterator()
                    Map.Entry<Object, TrackedSpringCacheEntry> eldest = it.next()
                    it.remove()
                    Object eldestKey = eldest.key
                    Object eldestBucket = eldest.value.bucketKey
                    trackedSpringCacheKeySet.remove(eldestKey)
                    Set<Object> bucket = springCacheKeysByBaseKey.get(eldestBucket)
                    if (bucket != null) {
                        bucket.remove(eldestKey)
                        if (bucket.isEmpty()) {
                            springCacheKeysByBaseKey.remove(eldestBucket)
                        }
                    }
                    if (evicted == null) {
                        evicted = new ArrayList<>()
                    }
                    evicted.add(new AbstractMap.SimpleImmutableEntry<>(eldestKey, eldest.value))
                }
            }
        }
        if (evicted != null) {
            for (Map.Entry<Object, TrackedSpringCacheEntry> entry : evicted) {
                removeSpringCacheKey(entry.value.viewName, entry.value.locale, entry.key)
            }
        }
    }

    private Set<Object> takeTrackedSpringCacheKeys(Object baseKey) {
        Object bucketKey = baseKey != null ? baseKey : NULL_CACHE_BASE_KEY
        synchronized (springCacheKeysLock) {
            Set<Object> keys = springCacheKeysByBaseKey.remove(bucketKey)
            if (keys == null || keys.isEmpty()) {
                return Collections.emptySet()
            }
            for (Object key : keys) {
                trackedSpringCacheKeys.remove(key)
                trackedSpringCacheKeySet.remove(key)
            }
            return keys
        }
    }

    private void removeSpringCacheKey(String viewName, Locale locale, Object cacheKey) {
        Object previousOverride = springCacheKeyOverride.get()
        springCacheKeyOverride.set(cacheKey)
        try {
            super.removeFromCache(viewName, locale)
        } finally {
            if (previousOverride != null) {
                springCacheKeyOverride.set(previousOverride)
            } else {
                springCacheKeyOverride.remove()
            }
        }
    }

    private Resource resolveResource(Class controllerClass, shortViewName) {
        Resource resource
        if (readsTemplatesFromProject()) {
            resource = new FileSystemResource(new File(BuildSettings.BASE_DIR, "src/main/templates/scaffolding/${shortViewName}.gsp"))
            if (resource.exists()) {
                return resource
            }
        }

        def url = IOUtils.findResourceRelativeToClass(controllerClass, "/META-INF/templates/scaffolding/${shortViewName}.gsp")
        resource = url ? new UrlResource(url) : null
        if (resource?.exists()) {
            return resource
        }

        if (templateOverridePluginDescriptor) {
            url = IOUtils.findResourceRelativeToClass(templateOverridePluginDescriptor, "/META-INF/templates/scaffolding/${shortViewName}.gsp")
            resource = url ? new UrlResource(url) : null
            if (resource?.exists()) {
                return resource
            }
        }
        resourceLoader.getResource("classpath:META-INF/templates/scaffolding/${shortViewName}.gsp")
    }

    /**
     * Whether templates are read from the project's {@code src/main/templates}, so that an edit to
     * one shows without a rebuild. That is so during development, unless the application runs from
     * ahead-of-time artifacts: there the pages compiled at build time are used whatever the
     * surroundings suggest, and a page is found by the template it was compiled from, which is the
     * packaged one.
     */
    protected boolean readsTemplatesFromProject() {
        return isDevelopmentMode() && !AotDetector.useGeneratedArtifacts()
    }

    /**
     * Whether the application is being developed. Overridable because that is derived from the
     * working directory when the class is loaded, and so cannot be varied any other way.
     */
    protected boolean isDevelopmentMode() {
        return Environment.isDevelopmentMode()
    }

    @Override
    protected View loadView(String viewName, Locale locale) throws Exception {
        def view = super.loadView(viewName, locale)
        GrailsWebRequest webRequest = GrailsWebRequest.lookup()

        if (isResolvingLayout(webRequest)) {
            return view
        }

        if (view != null) {
            if (!enableNamespaceViewDefaults) {
                return view
            }

            def controllerClass = webRequest?.controllerClass
            if (controllerClass?.namespace &&
                    isNonNamespacedControllerFallbackView(viewName, view, controllerClass, webRequest)) {
                String normalizedViewName = stripGspSuffix(viewName)
                Closure<List<String>> paths = { String shortViewName ->
                    // Only check namespace-specific template
                    ["${controllerClass.namespace}/${shortViewName}".toString()]
                }
                return (inNativeImage() ?
                        tryGenerateScaffoldedView(normalizedViewName, controllerClass, false, paths) :
                        tryGenerateScaffoldedView(normalizedViewName, controllerClass, paths)) ?: view
            }
            return view
        }

        return tryGenerateScaffoldedView(viewName, webRequest?.controllerClass)
    }

    private static boolean isResolvingLayout(GrailsWebRequest webRequest) {
        return Boolean.TRUE == webRequest?.request?.getAttribute(WebUtils.RESOLVING_LAYOUT_ATTRIBUTE)
    }

    /**
     * Whether {@code view} is a non-namespaced fallback view belonging to the current controller
     * itself (or an unresolved synthetic JSP fallback for an eligible controller request), rather
     * than a namespace-specific view, an explicitly selected shared view, a view in another
     * directory, or a layout decorator.
     */
    private boolean isNonNamespacedControllerFallbackView(String viewName, View view,
            GrailsControllerClass controllerClass, GrailsWebRequest webRequest) {
        String controllerName = controllerClass.logicalPropertyName ?: webRequest?.controllerName
        String shortName = controllerShortViewName(viewName, controllerName)
        if (shortName == null) {
            return false
        }
        if (view instanceof GroovyPageView) {
            String url = ((GroovyPageView) view).url
            if (!url) {
                return false
            }
            String relativePath = stripViewLocationPrefix(url)
            String expectedPath = "/${controllerName}/${shortName}${GSP_SUFFIX}"
            if (relativePath == expectedPath) {
                return true
            }
            String formattedShortName = groovyPageLocator?.resolveViewFormat(shortName)
            return formattedShortName != null && relativePath == "/${controllerName}/${formattedShortName}${GSP_SUFFIX}"
        }
        if (resolveJspViewEnabled && view instanceof InternalResourceView) {
            String url = ((InternalResourceView) view).url
            String expectedJspUrl = "${getPrefix() ?: ''}${stripGspSuffix(viewName)}${getSuffix() ?: ''}"
            if (url != expectedJspUrl) {
                return false
            }
            if (!jspResourceExists(url)) {
                return true
            }
            String relativePath = stripViewLocationPrefix(url)
            return relativePath == "/${controllerName}/${shortName}${JSP_SUFFIX}"
        }
        return false
    }

    private static String stripGspSuffix(String viewName) {
        return viewName.endsWith(GSP_SUFFIX) ?
                viewName.substring(0, viewName.length() - GSP_SUFFIX.length()) : viewName
    }

    private boolean jspResourceExists(String url) {
        if (!url) {
            return false
        }
        try {
            if (getServletContext()?.getResource(url) != null) {
                return true
            }
        } catch (MalformedURLException ignored) {
            // Invalid servlet resource path cannot match an existing JSP resource
        }
        Resource resource = getApplicationContext()?.getResource(url)
        return resource != null && resource.exists()
    }

    private static String controllerShortViewName(String viewName, String controllerName) {
        if (!viewName || !controllerName) {
            return null
        }
        String normalized = stripGspSuffix(viewName)
        if (normalized.startsWith('/layouts/')) {
            return null
        }
        String shortName
        if (!normalized.startsWith('/')) {
            shortName = normalized
        } else {
            String controllerPrefix = "/${controllerName}/"
            if (!normalized.startsWith(controllerPrefix)) {
                return null
            }
            shortName = normalized.substring(controllerPrefix.length())
        }
        if (!shortName || shortName.indexOf('/') >= 0 || shortName.indexOf('\\') >= 0 || shortName == '.' || shortName == '..') {
            return null
        }
        return shortName
    }

    private static String stripViewLocationPrefix(String url) {
        String path = url.startsWith('/') ? url : "/${url}"
        if (path.startsWith('/WEB-INF/')) {
            path = path.substring('/WEB-INF'.length())
        }
        if (path.startsWith('/plugins/')) {
            int webInfViewsIdx = path.indexOf('/WEB-INF/grails-app/views/')
            if (webInfViewsIdx >= 0) {
                return path.substring(webInfViewsIdx + '/WEB-INF/grails-app/views'.length())
            }
            int viewsIdx = path.indexOf('/grails-app/views/')
            if (viewsIdx >= 0) {
                return path.substring(viewsIdx + '/grails-app/views'.length())
            }
        }
        if (path.startsWith('/grails-app/views/')) {
            return path.substring('/grails-app/views'.length())
        }
        return path
    }

    /**
     * Attempts to generate a scaffolded view for the given controller from the template it uses for
     * a view it has none of: its namespace's, when it has a namespace and there is one, otherwise
     * the general one.
     * @param viewName The view name
     * @param controllerClass The controller class
     * @return The generated scaffolded view, or null if not applicable
     */
    protected View tryGenerateScaffoldedView(String viewName, GrailsControllerClass controllerClass) {
        return tryGenerateScaffoldedView(viewName, controllerClass) { String shortViewName ->
            controllerClass?.namespace ?
                    ["${controllerClass.namespace}/${shortViewName}".toString(), shortViewName] :
                    [shortViewName]
        }
    }

    /**
     * Attempts to generate a scaffolded view for the given controller
     * @param viewName The view name
     * @param controllerClass The controller class
     * @param templatePaths Closure giving, for a short view name, the template paths to try in order
     * @return The generated scaffolded view, or null if not applicable
     */
    protected View tryGenerateScaffoldedView(String viewName, GrailsControllerClass controllerClass, Closure<List<String>> templatePaths) {
        return tryGenerateScaffoldedView(viewName, controllerClass, true, templatePaths)
    }

    private View tryGenerateScaffoldedView(String viewName, GrailsControllerClass controllerClass,
            boolean allowRuntimeExpansion, Closure<List<String>> templatePaths) {
        def scaffoldValue = getScaffoldValue(controllerClass)
        if (!(scaffoldValue instanceof Class)) {
            return null
        }

        String cacheKey = buildCacheKey(viewName)

        // Check cache first
        def cachedScaffoldedView = enableReload ? null : generatedViewCache.get(cacheKey)
        if (cachedScaffoldedView != null) {
            return cachedScaffoldedView
        }

        def shortViewName = viewName.substring(viewName.lastIndexOf('/') + 1)
        for (String templatePath : templatePaths.call(shortViewName)) {
            Resource template = resolveResource(controllerClass.clazz, templatePath)
            if (template?.exists()) {
                return generateScaffoldedView((Class) scaffoldValue, templatePath, template, cacheKey, allowRuntimeExpansion)
            }
        }

        return null
    }

    private Object getScaffoldValue(GrailsControllerClass controllerClass) {
        if (!controllerClass) {
            return null
        }

        // Cache the scaffold value to avoid repeated reflection
        Class controllerClazz = controllerClass.clazz
        if (scaffoldValueCache.containsKey(controllerClazz)) {
            Object cached = scaffoldValueCache.get(controllerClazz)
            return cached == NULL_SCAFFOLD_VALUE ? null : cached
        }

        def scaffoldValue = controllerClass.getPropertyValue('scaffold')
        if (!scaffoldValue) {
            Scaffold scaffoldAnnotation = controllerClazz?.getAnnotation(Scaffold)
            if (scaffoldAnnotation) {
                // Check domain() attribute for view scaffolding - domain class is required for model generation.
                // Note: For @Scaffold(RestfulServiceController<T>), the AST transformation
                // (ScaffoldingControllerInjector) extracts T and sets it as domain() at compile time,
                // so this works for both @Scaffold(domain = User) and @Scaffold(RestfulServiceController<User>).
                scaffoldValue = scaffoldAnnotation.domain()
                if (scaffoldValue == Void) {
                    scaffoldValue = null
                }
            }
        }

        // Cache the result (even if null, to avoid repeated lookups)
        scaffoldValueCache.put(controllerClazz, scaffoldValue == null ? NULL_SCAFFOLD_VALUE : scaffoldValue)
        return scaffoldValue
    }

    private View generateScaffoldedView(Class scaffoldValue, String templatePath, Resource res, String cacheKey,
            boolean allowRuntimeExpansion = true) {
        Map<String, Object> model = model(scaffoldValue).asMap()
        byte[] template = read(res)
        View view = enableReload ? null : findPrecompiledView(templatePath, model, template)
        if (view == null) {
            if (!allowRuntimeExpansion) {
                return null
            }
            view = expandTemplate(model, template, cacheKey)
        }
        generatedViewCache.put(cacheKey, view)
        return view
    }

    /**
     * The page the build compiled from this template and model, if it compiled one.
     *
     * <p>Every decision about which template to use has been made by the time this is asked, the
     * same way whether or not anything was compiled, so this only replaces the expansion. The page
     * is found by the template and the model together: a template the build did not see finds
     * nothing and is expanded as it would be otherwise. For each scaffolded controller the build
     * compiles every copy of each template it can choose, so whichever copy was chosen has its
     * page.</p>
     */
    private View findPrecompiledView(String templatePath, Map<String, Object> model, byte[] template) {
        View view = findPage(ScaffoldedPages.uri(templatePath, model, template))
        if (view != null) {
            return view
        }
        reportMissingPage(templatePath, model)
        return null
    }

    private View findPage(String uri) {
        GroovyPageScriptSource page = groovyPageLocator.findPage(uri)
        return page == null ? null : createGroovyPageView(uri, page)
    }

    /**
     * Reports, once per page, a scaffolded view that has no compiled page where compiled pages are
     * in use. During development, and in an application's tests, which render the views as they
     * are, they are not, and nothing is reported.
     *
     * <p>On the JVM the template is expanded instead, as it always was, so that is worth no more
     * than a note. A native image cannot define the page's class at runtime, so there the
     * expansion that follows fails, and the warning says why.</p>
     */
    private void reportMissingPage(String templatePath, Map<String, Object> model) {
        if (!precompiledPagesInUse()) {
            LOG.debug('Expanding the scaffolding template {} for {}', templatePath, model.fullName)
            return
        }
        if (!reportedPages.add("${model.fullName}:${templatePath}".toString())) {
            return
        }
        if (inNativeImage()) {
            LOG.warn('Scaffolding template {} for {} was not compiled by the build, and a native image cannot expand it ' +
                    'at runtime. The scaffolding guide lists the pages the build compiles; otherwise give the controller ' +
                    'a view of its own.', templatePath, model.fullName)
        }
        else {
            LOG.info('Scaffolding template {} for {} was not compiled by the build, so it is expanded on first use',
                    templatePath, model.fullName)
        }
    }

    /** Whether pages compiled by the build are used, which is whether the page locator uses them. */
    protected boolean precompiledPagesInUse() {
        return groovyPageLocator.precompiledAvailable
    }

    /** Whether this runs in a native image, which cannot expand a template into a page at runtime. */
    protected boolean inNativeImage() {
        return NativeDetector.inNativeImage()
    }

    private View expandTemplate(Map<String, Object> model, byte[] template, String cacheKey) {
        String page = ScaffoldedPages.expand(template, model)
        def compiled = templateEngine.createTemplate(new ByteArrayResource(page.getBytes(templateEngine.gspEncoding), "view:$cacheKey"), !enableReload)
        def view = new GroovyPageView()
        view.setServletContext(getServletContext())
        view.setTemplate(compiled)
        view.setApplicationContext(getApplicationContext())
        view.setTemplateEngine(templateEngine)
        view.afterPropertiesSet()
        return view
    }

    private static byte[] read(Resource resource) {
        resource.inputStream.withCloseable { InputStream input -> input.bytes }
    }

    @Override
    void clearCache() {
        super.clearCache()
        synchronized (springCacheKeysLock) {
            trackedSpringCacheKeys.clear()
            trackedSpringCacheKeySet.clear()
            springCacheKeysByBaseKey.clear()
        }
        generatedViewCache.clear()
        scaffoldValueCache.clear()
    }

    private static final class TrackedSpringCacheEntry {

        private final Object bucketKey
        private final String viewName
        private final Locale locale

        TrackedSpringCacheEntry(Object bucketKey, String viewName, Locale locale) {
            this.bucketKey = bucketKey
            this.viewName = viewName
            this.locale = locale
        }
    }

    private static final class ResolvedViewCacheKey {

        private final Object baseKey
        private final String formattedViewName
        private final boolean hasWebRequest
        private final String pluginContextPath
        private final String webRequestNamespace
        private final String webRequestControllerName
        private final String controllerNamespace
        private final String controllerLogicalName
        private final Class<?> controllerClazz
        private final Class<?> requestControllerClazz
        private final boolean resolvingLayout
        private final boolean enableNamespaceViewDefaults
        private final int hash

        ResolvedViewCacheKey(Object baseKey, String formattedViewName, boolean hasWebRequest,
                String pluginContextPath, String webRequestNamespace, String webRequestControllerName,
                String controllerNamespace, String controllerLogicalName, Class<?> controllerClazz,
                Class<?> requestControllerClazz, boolean resolvingLayout, boolean enableNamespaceViewDefaults) {
            this.baseKey = baseKey
            this.formattedViewName = formattedViewName
            this.hasWebRequest = hasWebRequest
            this.pluginContextPath = pluginContextPath
            this.webRequestNamespace = webRequestNamespace
            this.webRequestControllerName = webRequestControllerName
            this.controllerNamespace = controllerNamespace
            this.controllerLogicalName = controllerLogicalName
            this.controllerClazz = controllerClazz
            this.requestControllerClazz = requestControllerClazz
            this.resolvingLayout = resolvingLayout
            this.enableNamespaceViewDefaults = enableNamespaceViewDefaults
            this.hash = Objects.hash(
                    baseKey, formattedViewName, hasWebRequest, pluginContextPath,
                    webRequestNamespace, webRequestControllerName, controllerNamespace,
                    controllerLogicalName, controllerClazz, requestControllerClazz,
                    resolvingLayout, enableNamespaceViewDefaults
            )
        }

        @Override
        boolean equals(Object obj) {
            if (this.is(obj)) {
                return true
            }
            if (!(obj instanceof ResolvedViewCacheKey)) {
                return false
            }
            ResolvedViewCacheKey other = (ResolvedViewCacheKey) obj
            return hasWebRequest == other.hasWebRequest &&
                    resolvingLayout == other.resolvingLayout &&
                    enableNamespaceViewDefaults == other.enableNamespaceViewDefaults &&
                    Objects.equals(baseKey, other.baseKey) &&
                    Objects.equals(formattedViewName, other.formattedViewName) &&
                    Objects.equals(pluginContextPath, other.pluginContextPath) &&
                    Objects.equals(webRequestNamespace, other.webRequestNamespace) &&
                    Objects.equals(webRequestControllerName, other.webRequestControllerName) &&
                    Objects.equals(controllerNamespace, other.controllerNamespace) &&
                    Objects.equals(controllerLogicalName, other.controllerLogicalName) &&
                    Objects.equals(controllerClazz, other.controllerClazz) &&
                    Objects.equals(requestControllerClazz, other.requestControllerClazz)
        }

        @Override
        int hashCode() {
            return hash
        }

        @Override
        String toString() {
            return "ResolvedViewCacheKey[baseKey=${baseKey}, formattedViewName=${formattedViewName}, " +
                    "hasWebRequest=${hasWebRequest}, pluginContextPath=${pluginContextPath}, " +
                    "webRequestNamespace=${webRequestNamespace}, webRequestControllerName=${webRequestControllerName}, " +
                    "controllerNamespace=${controllerNamespace}, controllerLogicalName=${controllerLogicalName}, " +
                    "controllerClazz=${controllerClazz?.name}, requestControllerClazz=${requestControllerClazz?.name}, " +
                    "resolvingLayout=${resolvingLayout}, enableNamespaceViewDefaults=${enableNamespaceViewDefaults}]"
        }
    }
}
