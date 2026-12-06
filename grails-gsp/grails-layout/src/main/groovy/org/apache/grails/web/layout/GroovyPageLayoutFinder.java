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
package org.apache.grails.web.layout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import groovy.lang.GroovyObject;

import jakarta.servlet.http.HttpServletRequest;

import com.opensymphony.module.sitemesh.Decorator;
import com.opensymphony.module.sitemesh.Page;
import com.opensymphony.sitemesh.Content;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.ViewResolver;

import grails.util.Environment;
import grails.util.GrailsClassUtils;
import grails.util.GrailsNameUtils;
import grails.util.GrailsStringUtils;
import grails.web.pages.GroovyPagesUriService;
import org.grails.core.artefact.ControllerArtefactHandler;
import org.grails.io.support.GrailsResourceUtils;
import org.grails.web.servlet.mvc.GrailsWebRequest;
import org.grails.web.servlet.view.AbstractGrailsView;
import org.grails.web.servlet.view.GrailsViewResolver;
import org.grails.web.servlet.view.LayoutViewResolver;
import org.grails.web.util.GrailsApplicationAttributes;
import org.grails.web.util.WebUtils;

/**
 * Provides the logic for GrailsLayoutDecoratorMapper without so many ties to
 * the Sitemesh API.
 *
 * @author Graeme Rocher
 * @since 2.0
 */
public class GroovyPageLayoutFinder implements ApplicationListener<ContextRefreshedEvent>, Ordered {

    private static final Logger LOG = LoggerFactory.getLogger(GrailsLayoutDecoratorMapper.class);
    private static final long LAYOUT_CACHE_EXPIRATION_MILLIS = Long.getLong("grails.gsp.reload.interval", 5000);
    private static final String LAYOUTS_PATH = "/layouts";
    private static final String VIEW_SUFFIX = ".gsp";

    private static final int ORDER = Ordered.LOWEST_PRECEDENCE - 1;

    private Map<String, DecoratorCacheValue> decoratorCache = new ConcurrentHashMap<>();
    private Map<LayoutCacheKey, DecoratorCacheValue> layoutDecoratorCache = new ConcurrentHashMap<>();

    private String defaultDecoratorName;
    private boolean gspReloadEnabled;
    private boolean cacheEnabled = (Environment.getCurrent() != Environment.DEVELOPMENT);
    private ViewResolver viewResolver;
    private boolean enableNonGspViews = false;

    @Override
    public int getOrder() {
        return ORDER;
    }

    public void setDefaultDecoratorName(String defaultDecoratorName) {
        this.defaultDecoratorName = defaultDecoratorName;
    }

    public void setEnableNonGspViews(boolean enableNonGspViews) {
        this.enableNonGspViews = enableNonGspViews;
    }

    public void setGspReloadEnabled(boolean gspReloadEnabled) {
        this.gspReloadEnabled = gspReloadEnabled;
    }

    public void setCacheEnabled(boolean cacheEnabled) {
        this.cacheEnabled = cacheEnabled;
    }

    public void setViewResolver(ViewResolver viewResolver) {
        if (viewResolver instanceof LayoutViewResolver) {
            this.viewResolver = ((LayoutViewResolver) viewResolver).getInnerViewResolver();
        } else {
            this.viewResolver = viewResolver;
        }
    }

    public Decorator findLayout(HttpServletRequest request, Content page) {
        return findLayout(request, GSPGrailsLayoutPage.content2htmlPage(page));
    }

    public Decorator findLayout(HttpServletRequest request, Page page) {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Evaluating layout for request: {}", request.getRequestURI());
        }
        final Object layoutAttribute = request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE);
        if (request.getAttribute(GroovyPagesUriService.RENDERING_VIEW_ATTRIBUTE) != null || layoutAttribute != null) {
            String layoutName = layoutAttribute == null ? null : layoutAttribute.toString();

            if (layoutName == null) {
                layoutName = page.getProperty("meta.layout");
            }

            Decorator d = null;

            if (GrailsStringUtils.isBlank(layoutName)) {
                GroovyObject controller = (GroovyObject) request.getAttribute(GrailsApplicationAttributes.CONTROLLER);
                if (controller != null) {
                    GrailsWebRequest webRequest = GrailsWebRequest.lookup(request);
                    String controllerName = webRequest.getControllerName();
                    if (controllerName == null) {
                        controllerName = GrailsNameUtils.getLogicalPropertyName(controller.getClass().getName(), ControllerArtefactHandler.TYPE);
                    }
                    String actionUri = webRequest.getAttributes().getControllerActionUri(request);

                    if (controllerName != null && actionUri != null) {

                        if (LOG.isDebugEnabled()) {
                            LOG.debug("Found controller in request, locating layout for controller [{}] and action [{}}]", controllerName, actionUri);
                        }

                        LayoutCacheKey cacheKey = null;
                        boolean cachedIsNull = false;

                        if (cacheEnabled) {
                            cacheKey = new LayoutCacheKey(controllerName, actionUri);
                            DecoratorCacheValue cacheValue = layoutDecoratorCache.get(cacheKey);
                            if (cacheValue != null && (!gspReloadEnabled || !cacheValue.isExpired())) {
                                d = cacheValue.getDecorator();
                                if (d == null) {
                                    cachedIsNull = true;
                                }
                            }
                        }

                        if (d == null && !cachedIsNull) {
                            d = resolveDecorator(request, controller, controllerName, actionUri);
                            if (cacheEnabled) {
                                if (LOG.isDebugEnabled() && d != null) {
                                    LOG.debug("Caching resolved layout {} for controller {} and action {}", d.getPage(), controllerName, actionUri);
                                }
                                layoutDecoratorCache.put(cacheKey, new DecoratorCacheValue(d));
                            }
                        }
                    }
                } else {
                    d = getApplicationDefaultDecorator(request);
                }
            } else {
                d = getNamedDecorator(request, layoutName);
            }

            if (d != null) {
                return d;
            }
        }
        return null;
    }

    protected Decorator getApplicationDefaultDecorator(HttpServletRequest request) {
        return getNamedDecorator(request, defaultDecoratorName == null ? "application" : defaultDecoratorName,
                !enableNonGspViews || defaultDecoratorName == null);
    }

    public Decorator getNamedDecorator(HttpServletRequest request, String name) {
        return getNamedDecorator(request, name, !enableNonGspViews);
    }

    public Decorator getNamedDecorator(HttpServletRequest request, String name, boolean viewMustExist) {
        if (GrailsStringUtils.isBlank(name) || WebUtils.NONE_LAYOUT.equals(name)) {
            return null;
        }

        if (cacheEnabled) {
            DecoratorCacheValue cacheValue = decoratorCache.get(name);
            if (cacheValue != null && (!gspReloadEnabled || !cacheValue.isExpired())) {
                return cacheValue.getDecorator();
            }
        }

        // The path cleanPath makes of the name, which is the one the layout was looked up by before, is tried first,
        // so every layout found by it is still found by it. cleanPath leaves whatever precedes a colon as it is, so
        // for a name with a colon the path with each segment resolved, the colon included, is tried next, and a name
        // that steps up past a colon names the layout it reaches. A name without a colon is looked up only as
        // cleanPath makes it, as before.
        String appended = GrailsResourceUtils.appendPiecesForUri(LAYOUTS_PATH, name);
        String cleaned = withOneLeadingSlash(GrailsResourceUtils.cleanPath(appended));
        String withinViews = name.indexOf(':') >= 0 ? withOneLeadingSlash(pathWithinViews(appended)) : null;
        List<String> paths = new ArrayList<>(2);
        if (isLookedUpWithinViews(cleaned)) {
            paths.add(cleaned);
        }
        if (withinViews != null && !withinViews.equals(cleaned) && isLookedUpWithinViews(withinViews)) {
            paths.add(withinViews);
        }
        if (paths.isEmpty()) {
            LOG.debug("Layout name [{}] names no path within the views directory; no layout", name);
            return null;
        }

        View view = null;
        try {
            for (String path : paths) {
                View candidate = viewResolver.resolveViewName(path, request.getLocale());
                // it's only possible to check that GroovyPageView exists
                if (viewMustExist && !(candidate instanceof AbstractGrailsView)) {
                    candidate = null;
                }
                if (candidate != null) {
                    view = candidate;
                    break;
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("Unable to resolve view", e);
        }

        Decorator d = null;
        if (view != null) {
            d = createDecorator(name, view);
        }

        if (cacheEnabled) {
            decoratorCache.put(name, new DecoratorCacheValue(d));
        }
        return d;
    }

    /**
     * The layout path with its {@code .} and {@code ..} segments resolved, a colon treated as any other character, or
     * {@code null} when it reaches above the views directory or, once resolved, contains {@code %}. It is looked up
     * when the path {@code cleanPath} makes of the name names no layout, and only for a name with a colon. An empty
     * segment within the path, as between two backslashes, is kept as {@code cleanPath} keeps it, so a {@code ..}
     * after it removes it, not the segment before it. A layout name may use {@code ..} to name a view outside
     * {@code /layouts}, but not reach above the views directory. The segments are resolved one by one, as the file
     * system resolves them, a colon included: {@code GrailsResourceUtils.cleanPath} takes whatever precedes a colon
     * as a prefix it leaves as it is, so a name that steps up and then names a layout within the views directory
     * would be refused, and one that steps up past a colon would not be resolved at all. A trailing slash is kept, as
     * {@code cleanPath} keeps it, so {@code main/} does not name {@code main}. The path is resolved before the
     * locator adds {@code .gsp}, as {@code cleanPath} resolved it, so {@code main/.} and {@code main/sub/..} name
     * {@code /layouts/main}. A last segment of {@code ..} that has nothing left to remove stays, because the locator
     * then makes it part of the file name {@code ...gsp} in the views directory: {@code ../..} and {@code ../../.}
     * name {@code /..}. Any other {@code ..} that has nothing left to remove reaches above the views directory, as
     * does one followed by a slash: {@code ../../} is looked up as {@code /../.gsp}. The resolved path, not the
     * name, is what the locator looks up, so {@code theme%/../main} names {@code /layouts/main}, as it did before.
     */
    private static String pathWithinViews(String path) {
        path = path.replace('\\', '/');
        String[] parts = path.split("/");
        List<String> segments = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) {
            String segment = parts[i];
            if (segment.isEmpty() && i > 0) {
                // An empty segment within the path, as between two backslashes, is one a .. removes, as cleanPath
                // removes it: main\\.. names main.
                segments.add(segment);
                continue;
            }
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment) && !segments.isEmpty()) {
                segments.remove(segments.size() - 1);
            } else if ("..".equals(segment) && (path.endsWith("/") || !onlyCurrentSegmentsAfter(parts, i))) {
                return null;
            } else {
                segments.add(segment);
            }
        }
        String resolved = "/" + String.join("/", segments);
        if (path.endsWith("/") && !segments.isEmpty()) {
            resolved += "/";
        }
        if (resolved.indexOf('%') >= 0) {
            return null;
        }
        return resolved;
    }

    /**
     * The path with the slashes it starts with reduced to one. Once its segments are resolved, a path such as
     * {@code /layouts/..//x}, made of {@code ..\\x}, starts with {@code //}, which names the same file as {@code /x}
     * on Unix but a network location on Windows, where {@code //host/share} is a UNC path.
     */
    private static String withOneLeadingSlash(String path) {
        if (path == null || !path.startsWith("//")) {
            return path;
        }
        int start = 0;
        while (start < path.length() - 1 && path.charAt(start + 1) == '/') {
            start++;
        }
        return path.substring(start);
    }

    private static boolean onlyCurrentSegmentsAfter(String[] parts, int index) {
        for (int i = index + 1; i < parts.length; i++) {
            if (!".".equals(parts[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the locator looks a layout path up within the views directory: the path has no {@code %}, which a
     * resource loader that decodes it would read, as in {@code %2e%2e}, and neither the path with the {@code .gsp} the
     * locator adds nor that path with its segments resolved, as a resource loader that resolves them reads it, leaves
     * the views directory. {@code cleanPath} leaves a {@code ..} it has nothing to remove for, and the segments before
     * a colon, as they are, so {@code /layouts/../WEB-INFfile:/x} is one such path: resolved, it is
     * {@code /WEB-INFfile:/x}.
     */
    private static boolean isLookedUpWithinViews(String path) {
        if (path.indexOf('%') >= 0) {
            return false;
        }
        String lookedUp = path + VIEW_SUFFIX;
        String resolved = resolvedWithinViews(lookedUp);
        return resolved != null && !leavesViewsOnceLookedUp(lookedUp) && !leavesViewsOnceLookedUp(resolved);
    }

    /**
     * The path with its {@code .} and {@code ..} segments resolved, as the file system resolves them, or {@code null}
     * when it steps above the views directory.
     */
    private static String resolvedWithinViews(String path) {
        List<String> segments = new ArrayList<>();
        for (String segment : path.replace('\\', '/').split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (segments.isEmpty()) {
                    return null;
                }
                segments.remove(segments.size() - 1);
            } else {
                segments.add(segment);
            }
        }
        return "/" + String.join("/", segments);
    }

    /**
     * Whether the locator would look a layout path up outside the views directory. The locator removes
     * {@code /WEB-INF} and {@code grails-app/views/} from the start of a path before looking it up, so what is left
     * of a path such as {@code /WEB-INF../x} or {@code /WEB-INFfile:/x} is no longer a path in the application: it
     * starts with {@code ..}, or has a colon in its first segment, which a resource loader reads as a location of its
     * own, such as {@code file:/x} or {@code classpath:x}. A path that still starts with {@code /}, such as
     * {@code /layouts/a:b}, is looked up as it is. The locator adds {@code .gsp} to a path before it removes the
     * prefixes, so the path is checked with it: {@code /WEB-INF...gsp} is looked up as {@code ...gsp}, a file in the
     * views directory, while {@code /WEB-INF../x.gsp} is looked up as {@code ../x.gsp}. What is left of a path such
     * as {@code /WEB-INF//host/x} starts with two slashes, which on Windows name a network location, so it leaves the
     * views directory too.
     */
    private static boolean leavesViewsOnceLookedUp(String lookedUp) {
        if (lookedUp.startsWith(GrailsResourceUtils.WEB_INF)) {
            lookedUp = lookedUp.substring(GrailsResourceUtils.WEB_INF.length());
        }
        if (lookedUp.startsWith("/" + GrailsResourceUtils.VIEWS_DIR_PATH)) {
            lookedUp = lookedUp.substring(GrailsResourceUtils.VIEWS_DIR_PATH.length() + 1);
        }
        if (lookedUp.startsWith(GrailsResourceUtils.VIEWS_DIR_PATH)) {
            lookedUp = lookedUp.substring(GrailsResourceUtils.VIEWS_DIR_PATH.length());
        }
        if (lookedUp.length() > 1 && isSeparator(lookedUp.charAt(0)) && isSeparator(lookedUp.charAt(1))) {
            return true;
        }
        if (lookedUp.startsWith("/") || lookedUp.startsWith("\\")) {
            return false;
        }
        int separator = lookedUp.indexOf('/');
        String first = separator < 0 ? lookedUp : lookedUp.substring(0, separator);
        return "..".equals(first) || first.indexOf(':') >= 0;
    }

    private static boolean isSeparator(char c) {
        return c == '/' || c == '\\';
    }

    private Decorator resolveDecorator(HttpServletRequest request, GroovyObject controller, String controllerName,
                                       String actionUri) {
        Decorator d = null;

        Object layoutProperty = GrailsClassUtils.getStaticPropertyValue(controller.getClass(), "layout");
        if (layoutProperty instanceof CharSequence) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("layout property found in controller, looking for template named {}", layoutProperty);
            }
            d = getNamedDecorator(request, layoutProperty.toString());
        } else {
            if (!GrailsStringUtils.isBlank(actionUri)) {
                d = getNamedDecorator(request, actionUri.substring(1), true);
            }

            if (d == null && !GrailsStringUtils.isBlank(controllerName)) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Action layout not found, trying controller");
                }
                d = getNamedDecorator(request, controllerName, true);
            }

            if (d == null) {
                d = getApplicationDefaultDecorator(request);
            }
        }

        return d;
    }

    private Decorator createDecorator(String decoratorName, View view) {
        return new SpringMVCViewDecorator(decoratorName, view);
    }

    private static class LayoutCacheKey {
        private String controllerName;
        private String actionUri;

        public LayoutCacheKey(String controllerName, String actionUri) {
            this.controllerName = controllerName;
            this.actionUri = actionUri;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;

            LayoutCacheKey that = (LayoutCacheKey) o;

            if (!actionUri.equals(that.actionUri)) return false;
            if (!controllerName.equals(that.controllerName)) return false;

            return true;
        }

        @Override
        public int hashCode() {
            int result = controllerName.hashCode();
            result = 31 * result + actionUri.hashCode();
            return result;
        }
    }

    private static class DecoratorCacheValue {
        Decorator decorator;
        long createTimestamp = System.currentTimeMillis();

        public DecoratorCacheValue(Decorator decorator) {
            this.decorator = decorator;
        }

        public Decorator getDecorator() {
            return decorator;
        }

        public boolean isExpired() {
            return System.currentTimeMillis() - createTimestamp > LAYOUT_CACHE_EXPIRATION_MILLIS;
        }
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        if (!(viewResolver instanceof GrailsViewResolver)) {
            setViewResolver(event.getApplicationContext().getBean(GrailsViewResolver.class));
        }
    }
}
