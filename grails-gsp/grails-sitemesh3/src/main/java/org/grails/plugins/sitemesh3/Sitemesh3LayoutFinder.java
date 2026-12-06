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
package org.grails.plugins.sitemesh3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import groovy.lang.GroovyObject;

import jakarta.servlet.http.HttpServletRequest;

import org.sitemesh.DecoratorSelector;
import org.sitemesh.SiteMeshContext;
import org.sitemesh.content.Content;
import org.sitemesh.content.ContentProperty;
import org.sitemesh.webapp.WebAppContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grails.util.Environment;
import grails.util.GrailsClassUtils;
import grails.util.GrailsNameUtils;
import grails.util.GrailsStringUtils;
import org.grails.core.artefact.ControllerArtefactHandler;
import org.grails.io.support.GrailsResourceUtils;
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator;
import org.grails.web.servlet.mvc.GrailsWebRequest;
import org.grails.web.util.GrailsApplicationAttributes;
import org.grails.web.util.WebUtils;

/**
 * {@link DecoratorSelector} that resolves layout paths using Grails
 * conventions. The resolution order is:
 *
 * <ol>
 *   <li>Request attribute {@link WebUtils#LAYOUT_ATTRIBUTE}</li>
 *   <li>Content {@code meta.layout} property</li>
 *   <li>Controller's {@code static layout = 'x'} property</li>
 *   <li>{@code /layouts/<controllerName>/<actionUri>.gsp}</li>
 *   <li>{@code /layouts/<controllerName>.gsp}</li>
 *   <li>Configured default (e.g. {@code grails.sitemesh.default.layout})</li>
 * </ol>
 *
 * <p>Results are cached by (controllerName, actionUri) outside of the
 * DEVELOPMENT environment. Both caches are unbounded in entry count,
 * but are naturally bounded by the number of distinct (controllerName,
 * actionUri) pairs in the application — typically a small, fixed set.</p>
 */
public class Sitemesh3LayoutFinder implements DecoratorSelector<SiteMeshContext> {

    private static final Logger LOG = LoggerFactory.getLogger(Sitemesh3LayoutFinder.class);

    private static final String LAYOUTS_PATH = "/layouts";
    private static final String VIEW_SUFFIX = ".gsp";

    private final GrailsConventionGroovyPageLocator groovyPageLocator;

    private String defaultDecoratorName;
    private boolean gspReloadEnabled;
    private boolean cacheEnabled = (Environment.getCurrent() != Environment.DEVELOPMENT);
    // Configurable via grails.sitemesh.layout.cache.interval (milliseconds).
    // Defaults to 5000 ms. Only consulted when gspReloadEnabled is true.
    private long layoutCacheExpirationMillis = 5000L;

    private final Map<String, LayoutCacheValue> namedDecoratorCache = new ConcurrentHashMap<>();
    private final Map<LayoutCacheKey, LayoutCacheValue> layoutDecoratorCache = new ConcurrentHashMap<>();

    public Sitemesh3LayoutFinder(GrailsConventionGroovyPageLocator groovyPageLocator) {
        this.groovyPageLocator = groovyPageLocator;
    }

    public void setDefaultDecoratorName(String defaultDecoratorName) {
        this.defaultDecoratorName = defaultDecoratorName;
    }

    public void setGspReloadEnabled(boolean gspReloadEnabled) {
        this.gspReloadEnabled = gspReloadEnabled;
    }

    public void setCacheEnabled(boolean cacheEnabled) {
        this.cacheEnabled = cacheEnabled;
    }

    public void setLayoutCacheExpirationMillis(long layoutCacheExpirationMillis) {
        this.layoutCacheExpirationMillis = layoutCacheExpirationMillis;
    }

    @Override
    public String[] selectDecoratorPaths(Content content, SiteMeshContext context) {
        if (!(context instanceof WebAppContext)) {
            return toArray(resolveByName(defaultDecoratorName));
        }
        HttpServletRequest request = ((WebAppContext) context).getRequest();

        Object layoutAttribute = request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE);
        String layoutName = layoutAttribute == null ? null : layoutAttribute.toString();

        if (GrailsStringUtils.isBlank(layoutName) && content != null) {
            layoutName = extractMetaLayout(content);
        }

        if (!GrailsStringUtils.isBlank(layoutName)) {
            return resolveMany(layoutName);
        }

        GroovyObject controller = (GroovyObject) request.getAttribute(GrailsApplicationAttributes.CONTROLLER);
        if (controller == null) {
            return toArray(resolveByName(defaultDecoratorName));
        }

        GrailsWebRequest webRequest = GrailsWebRequest.lookup(request);
        String controllerName = webRequest != null ? webRequest.getControllerName() : null;
        if (controllerName == null) {
            controllerName = GrailsNameUtils.getLogicalPropertyName(controller.getClass().getName(), ControllerArtefactHandler.TYPE);
        }
        String actionUri = webRequest != null ? webRequest.getAttributes().getControllerActionUri(request) : null;

        if (controllerName == null || actionUri == null) {
            return toArray(resolveByName(defaultDecoratorName));
        }

        LayoutCacheKey cacheKey = null;
        if (cacheEnabled) {
            cacheKey = new LayoutCacheKey(controllerName, actionUri);
            LayoutCacheValue cached = layoutDecoratorCache.get(cacheKey);
            if (cached != null && (!gspReloadEnabled || !cached.isExpired(layoutCacheExpirationMillis))) {
                return toArray(cached.path);
            }
        }

        String resolved = resolveByConvention(controller, controllerName, actionUri);
        if (cacheEnabled) {
            layoutDecoratorCache.put(cacheKey, new LayoutCacheValue(resolved));
        }
        return toArray(resolved);
    }

    private String extractMetaLayout(Content content) {
        ContentProperty props = content.getExtractedProperties();
        if (props == null) {
            return null;
        }
        if (!props.hasChild("meta") || !props.getChild("meta").hasChild("layout")) {
            return null;
        }
        return props.getChild("meta").getChild("layout").getValue();
    }

    private String resolveByConvention(GroovyObject controller, String controllerName, String actionUri) {
        Object layoutProperty = GrailsClassUtils.getStaticPropertyValue(controller.getClass(), "layout");
        if (layoutProperty instanceof CharSequence) {
            return resolveByName(layoutProperty.toString());
        }
        if (!GrailsStringUtils.isBlank(actionUri)) {
            String actionLayout = actionUri.startsWith("/") ? actionUri.substring(1) : actionUri;
            String resolved = resolveByName(actionLayout);
            if (resolved != null) {
                return resolved;
            }
        }
        String resolved = resolveByName(controllerName);
        if (resolved != null) {
            return resolved;
        }
        return resolveByName(defaultDecoratorName);
    }

    private String resolveByName(String name) {
        if (GrailsStringUtils.isBlank(name) || WebUtils.NONE_LAYOUT.equals(name)) {
            return null;
        }

        LayoutCacheValue cached = namedDecoratorCache.get(name);
        if (cacheEnabled && cached != null && (!gspReloadEnabled || !cached.isExpired(layoutCacheExpirationMillis))) {
            return cached.path;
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
        String resolved = null;
        for (String path : paths) {
            if (groovyPageLocator != null && groovyPageLocator.findViewByPath(path) != null) {
                resolved = path;
                break;
            }
        }

        if (cacheEnabled) {
            namedDecoratorCache.put(name, new LayoutCacheValue(resolved));
        }
        return resolved;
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

    private static String[] toArray(String value) {
        return value == null ? new String[0] : new String[] {value};
    }

    // Handles comma-separated decorator names from meta/attribute sources
    // (e.g. <meta name="layout" content="a, b"/>), resolving each to a layout
    // path. Matches SiteMesh 3's convention of applying multiple decorators
    // in order.
    private String[] resolveMany(String layoutName) {
        if (layoutName.indexOf(',') < 0) {
            return toArray(resolveByName(layoutName));
        }
        List<String> resolved = new ArrayList<>();
        for (String part : layoutName.split(",")) {
            String trimmed = part.trim();
            if (GrailsStringUtils.isBlank(trimmed)) {
                continue;
            }
            String path = resolveByName(trimmed);
            if (path != null) {
                resolved.add(path);
            }
        }
        return resolved.toArray(new String[0]);
    }

    private static final class LayoutCacheKey {
        final String controllerName;
        final String actionUri;

        LayoutCacheKey(String controllerName, String actionUri) {
            this.controllerName = controllerName;
            this.actionUri = actionUri;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof LayoutCacheKey)) return false;
            LayoutCacheKey that = (LayoutCacheKey) o;
            return controllerName.equals(that.controllerName) && actionUri.equals(that.actionUri);
        }

        @Override
        public int hashCode() {
            return 31 * controllerName.hashCode() + actionUri.hashCode();
        }
    }

    private static final class LayoutCacheValue {
        final String path;
        final long createdAt = System.currentTimeMillis();

        LayoutCacheValue(String path) {
            this.path = path;
        }

        boolean isExpired(long expirationMillis) {
            return System.currentTimeMillis() - createdAt > expirationMillis;
        }
    }
}
