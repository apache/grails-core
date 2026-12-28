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
package org.grails.gsp.io;

import java.io.File;
import java.security.PrivilegedAction;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.regex.Pattern;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import org.springframework.aot.AotDetector;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ResourceLoaderAware;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;
import grails.plugins.PluginManagerAware;
import grails.util.CollectionUtils;
import grails.util.Environment;
import org.grails.gsp.GroovyPage;
import org.grails.gsp.GroovyPageBinding;
import org.grails.io.support.GrailsResourceUtils;
import org.grails.plugins.BinaryGrailsPlugin;
import org.grails.taglib.TemplateVariableBinding;

/**
 * Used to locate GSPs whether in development or WAR deployed mode from static
 * resources, custom resource loaders and binary plugins.
 *
 * @author Graeme Rocher
 * @since 2.0
 */
public class DefaultGroovyPageLocator implements GroovyPageLocator, ResourceLoaderAware, ApplicationContextAware, PluginManagerAware {

    private static final Log LOG = LogFactory.getLog(DefaultGroovyPageLocator.class);
    public static final String PATH_TO_WEB_INF_VIEWS = "/WEB-INF/grails-app/views";
    private static final String SLASHED_VIEWS_DIR_PATH = "/" + GrailsResourceUtils.VIEWS_DIR_PATH;
    private static final String PLUGINS_PATH = "/plugins/";
    private static final String BLANK = "";
    protected Collection<ResourceLoader> resourceLoaders = new ConcurrentLinkedQueue<>();
    /** The separators a resource loader and Windows read in a URI: {@code /} and {@code \}. */
    private static final Pattern SEPARATORS = Pattern.compile("[/\\\\]");

    protected GrailsPluginManager pluginManager;
    private ConcurrentMap<String, String> precompiledGspMap;
    protected boolean warDeployed = Environment.isWarDeployed();
    protected boolean reloadEnabled = !warDeployed;
    private Set<String> reloadedPrecompiledGspClassNames = new CopyOnWriteArraySet<>();

    public void setResourceLoader(ResourceLoader resourceLoader) {
        addResourceLoader(resourceLoader);
    }

    public void addResourceLoader(ResourceLoader resourceLoader) {
        if (resourceLoader != null && !resourceLoaders.contains(resourceLoader)) {
            resourceLoaders.add(resourceLoader);
        }
    }

    public void setPrecompiledGspMap(Map<String, String> precompiledGspMap) {
        if (precompiledGspMap == null) {
            this.precompiledGspMap = null;
        } else {
            this.precompiledGspMap = new ConcurrentHashMap<>(precompiledGspMap);
        }
    }

    public GroovyPageScriptSource findPage(final String uri) {
        if (reachesAboveRoot(uri)) {
            // A binary plugin's project directory checks the URI as its file system reads it.
            return findPageInPluginProjectDirectories(uri);
        }
        GroovyPageScriptSource scriptSource = findResourceScriptSource(uri);
        if (scriptSource == null) {
            scriptSource = findBinaryScriptSource(uri);
        }
        if (scriptSource == null) {
            scriptSource = findResourceScriptSourceInPlugins(uri);
        }
        return scriptSource;
    }

    protected Resource findReloadablePage(final String uri) {
        if (reachesAboveRoot(uri)) {
            return null;
        }
        Resource resource = findResource(uri);
        if (resource == null) {
            resource = findResourceInPlugins(uri);
        }
        return resource;
    }

    public GroovyPageScriptSource findPageInBinding(String pluginName, String uri, TemplateVariableBinding binding) {
        // The URI is checked where it is looked up as it is; where it is looked up under the plugin's context path,
        // findPageInBinding(String, TemplateVariableBinding) checks it with that path, which it may step up into.
        boolean uriReachesAboveRoot = reachesAboveRoot(uri);
        GroovyPageScriptSource scriptSource = null;
        String contextPath = resolveContextPath(pluginName, uri, binding);
        String fullURI = GrailsResourceUtils.appendPiecesForUri(contextPath, uri);

        if (pluginManager != null) {
            GrailsPlugin grailsPlugin = pluginManager.getGrailsPlugin(pluginName);
            if (grailsPlugin instanceof BinaryGrailsPlugin) {
                BinaryGrailsPlugin binaryGrailsPlugin = (BinaryGrailsPlugin) grailsPlugin;
                if (binaryGrailsPlugin.getProjectDirectory() != null) {
                    // The project directory checks the URI as its file system reads it.
                    scriptSource = resolveViewInPluginProjectDirectory(binaryGrailsPlugin, uri);
                }
                else if (!uriReachesAboveRoot) {
                    scriptSource = resolveViewInBinaryPlugin(binaryGrailsPlugin, uri);
                }
            }
        }

        if (scriptSource == null) {
            scriptSource = findPageInBinding(fullURI, binding);
        }

        if (scriptSource == null && !uriReachesAboveRoot) {
            scriptSource = findResourceScriptSource(uri);
        }

        //last effort to resolve and force name of plugin to use camel case
        if (scriptSource == null) {
            contextPath = resolveContextPath(pluginName, uri, binding, true);
            scriptSource = findPageInBinding(GrailsResourceUtils.appendPiecesForUri(contextPath, uri), binding);
        }

        return scriptSource;
    }

    protected String resolveContextPath(String pluginName, String uri, TemplateVariableBinding binding) {
        return resolveContextPath(pluginName, uri, binding, false);
    }

    protected String resolveContextPath(String pluginName, String uri, TemplateVariableBinding binding, boolean forceCamelCase) {
        String contextPath = null;

        if (uri.startsWith("/plugins/")) {
            contextPath = BLANK;
        } else if (pluginName != null && pluginManager != null) {
            contextPath = pluginManager.getPluginPath(pluginName);
        } else if (binding instanceof GroovyPageBinding) {
            String pluginContextPath = ((GroovyPageBinding) binding).getPluginContextPath();
            contextPath = pluginContextPath != null ? pluginContextPath : BLANK;
        } else {
            contextPath = BLANK;
        }

        return contextPath;
    }

    public void removePrecompiledPage(GroovyPageCompiledScriptSource scriptSource) {
        reloadedPrecompiledGspClassNames.add(scriptSource.getCompiledClass().getName());
        if (scriptSource.getURI() != null && precompiledGspMap != null) {
            precompiledGspMap.remove(scriptSource.getURI());
        }
    }

    public GroovyPageScriptSource findPageInBinding(String uri, TemplateVariableBinding binding) {
        // Each path is checked as it is looked up: the URI where it is looked up as it is, and the page plugin's view
        // path once the URI is added to it.
        boolean uriReachesAboveRoot = reachesAboveRoot(uri);
        GroovyPageScriptSource scriptSource = uriReachesAboveRoot ? null : findResourceScriptSource(uri);

        if (scriptSource == null) {
            GrailsPlugin pagePlugin = binding instanceof GroovyPageBinding ? ((GroovyPageBinding) binding).getPagePlugin() : null;
            if (pagePlugin instanceof BinaryGrailsPlugin) {
                if (!uriReachesAboveRoot) {
                    BinaryGrailsPlugin binaryPlugin = (BinaryGrailsPlugin) pagePlugin;
                    scriptSource = resolveViewInBinaryPlugin(binaryPlugin, uri);
                }
            } else if (pagePlugin != null) {
                String pluginViewPath = resolvePluginViewPath(uri, pagePlugin);
                if (!reachesAboveRoot(pluginViewPath)) {
                    scriptSource = findResourceScriptSource(pluginViewPath);
                }
            }
        }

        if (scriptSource == null) {
            scriptSource = uriReachesAboveRoot ? findPageInPluginProjectDirectories(uri) : findBinaryScriptSource(uri);
        }

        return scriptSource;
    }

    protected GroovyPageScriptSource resolveViewInBinaryPlugin(BinaryGrailsPlugin binaryPlugin, String uri) {
        GroovyPageScriptSource scriptSource = null;
        uri = removeViewLocationPrefixes(uri);
        uri = GrailsResourceUtils.appendPiecesForUri(PATH_TO_WEB_INF_VIEWS, uri);
        Class<?> viewClass = binaryPlugin.resolveView(uri);
        if (viewClass != null && !reloadedPrecompiledGspClassNames.contains(viewClass.getName())) {
            scriptSource = createGroovyPageCompiledScriptSource(uri, uri, viewClass);
            // we know we have binary plugin, sp setting to null in the resourceCallable to skip reloading.
            ((GroovyPageCompiledScriptSource) scriptSource).setResourceCallable(null);
        }
        return scriptSource;
    }

    protected GroovyPageCompiledScriptSource createGroovyPageCompiledScriptSource(final String uri, String fullPath, Class<?> viewClass) {
        GroovyPageCompiledScriptSource scriptSource = new GroovyPageCompiledScriptSource(uri, fullPath, viewClass);
        if (reloadEnabled) {
            scriptSource.setResourceCallable(new PrivilegedAction<>() {
                public Resource run() {
                    return findReloadablePage(uri);
                }
            });
        }
        return scriptSource;
    }

    protected GroovyPageScriptSource findBinaryScriptSource(String uri) {
        if (pluginManager == null) {
            return null;
        }

        List<GrailsPlugin> allPlugins = Arrays.asList(pluginManager.getAllPlugins());
        Collections.reverse(allPlugins);

        for (GrailsPlugin plugin : allPlugins) {
            if (!(plugin instanceof BinaryGrailsPlugin)) {
                continue;
            }

            BinaryGrailsPlugin binaryPlugin = (BinaryGrailsPlugin) plugin;
            if (LOG.isDebugEnabled()) {
                LOG.debug(String.format("Searching plugin [%s] for GSP view [%s]", plugin.getName(), uri));
            }
            GroovyPageScriptSource scriptSource = resolveViewInBinaryPlugin(binaryPlugin, uri);
            if (scriptSource != null) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug(String.format("Found GSP view [%s] in plugin [%s]", uri, plugin.getName()));
                }
                return scriptSource;
            }
            else if (binaryPlugin.getProjectDirectory() != null) {
                scriptSource = resolveViewInPluginProjectDirectory(binaryPlugin, uri);
                if (scriptSource != null) {
                    return scriptSource;
                }
            }
        }

        return null;
    }

    /**
     * Looks a URI up as a file in the views directory of each binary plugin that has a project directory, for a URI
     * that {@link #reachesAboveRoot(String)} refuses everywhere else: the project directory checks it as its file
     * system reads it.
     */
    private GroovyPageScriptSource findPageInPluginProjectDirectories(String uri) {
        if (pluginManager == null) {
            return null;
        }
        List<GrailsPlugin> allPlugins = Arrays.asList(pluginManager.getAllPlugins());
        Collections.reverse(allPlugins);
        for (GrailsPlugin plugin : allPlugins) {
            if (plugin instanceof BinaryGrailsPlugin && ((BinaryGrailsPlugin) plugin).getProjectDirectory() != null) {
                GroovyPageScriptSource scriptSource = resolveViewInPluginProjectDirectory((BinaryGrailsPlugin) plugin, uri);
                if (scriptSource != null) {
                    return scriptSource;
                }
            }
        }
        return null;
    }

    /**
     * Looks a URI up as a file in the views directory of a binary plugin's project directory. The file system reads
     * the URI as given, with {@code /} as its only separator on Unix and with {@code /} and {@code \} on Windows, so
     * the URI is checked here as it reads it, whatever {@link #reachesAboveRoot(String)} checks for a subclass whose
     * own search paths read the URI otherwise.
     */
    private GroovyPageScriptSource resolveViewInPluginProjectDirectory(BinaryGrailsPlugin binaryPlugin, String uri) {
        String[] segments = File.separatorChar == '\\' ? SEPARATORS.split(uri) : uri.split("/");
        if (climbsAboveStart(segments)) {
            return null;
        }
        File projectDirectory = binaryPlugin.getProjectDirectory();
        // VIEWS_DIR_PATH ends with a slash, so a URI that does not start with one is still looked up in the views
        // directory, as findPageInBinding looks it up, rather than in a directory whose name starts with "views".
        File f = new File(projectDirectory, GrailsResourceUtils.VIEWS_DIR_PATH + uri);
        if (f.exists()) {
            return new GroovyPageResourceScriptSource(uri, new FileSystemResource(f));
        }
        return null;
    }

    protected GroovyPageScriptSource findResourceScriptSourceInPlugins(String uri) {
        if (pluginManager == null) {
            return null;
        }

        for (GrailsPlugin plugin : pluginManager.getAllPlugins()) {
            if (plugin instanceof BinaryGrailsPlugin) {
                continue;
            }

            GroovyPageScriptSource scriptSource = findResourceScriptSource(resolvePluginViewPath(uri, plugin));
            if (scriptSource != null) {
                return scriptSource;
            }
        }

        return null;
    }

    protected Resource findResourceInPlugins(String uri) {
        if (pluginManager == null) {
            return null;
        }

        for (GrailsPlugin plugin : pluginManager.getAllPlugins()) {
            if (plugin instanceof BinaryGrailsPlugin) {
                continue;
            }

            Resource resource = findResource(resolvePluginViewPath(uri, plugin));
            if (resource != null) {
                return resource;
            }
        }

        return null;
    }

    protected String resolvePluginViewPath(String uri, GrailsPlugin plugin) {
        uri = removeViewLocationPrefixes(uri);
        return GrailsResourceUtils.appendPiecesForUri(plugin.getPluginPath(), GrailsResourceUtils.VIEWS_DIR_PATH, uri);
    }

    protected String removeViewLocationPrefixes(String uri) {
        uri = removePrefix(uri, GrailsResourceUtils.WEB_INF);
        uri = removePrefix(uri, SLASHED_VIEWS_DIR_PATH);
        uri = removePrefix(uri, GrailsResourceUtils.VIEWS_DIR_PATH);
        return uri;
    }

    /**
     * Removes a prefix from the start of a URI. What is left of the URI, such as {@code ../x} of {@code /WEB-INF../x}
     * or {@code file:/x} of {@code /WEB-INFfile:/x}, is checked by {@link #reachesAboveRoot(String)} as it is looked
     * up, so a URI that is no longer a path in the application once the prefix is removed names no page.
     */
    protected String removePrefix(String uri, String prefix) {
        if (uri.startsWith(prefix)) {
            uri = uri.substring(prefix.length());
        }
        return uri;
    }

    /**
     * Whether a page URI reaches above the directory it is looked up in. A URI may use {@code ..} to name a page
     * elsewhere in the application, such as {@code /book/../shared/main}, but a URI such as {@code /../main} names no
     * page. Nor does a URI that contains {@code %}, or one that a resource loader would read as a location of its own,
     * such as {@code file:/x} or {@code classpath:x}, rather than as a path in the application.
     *
     * <p>Where GSPs are loaded from the file system (in development, when {@code grails.gsp.view.dir} is set, or in
     * a WAR with GSP reloading enabled), the resource loader resolves {@code ..} on the file system, so such a URI
     * could make any {@code .gsp} file the process can read render, and run. So could {@code %2e%2e}: the loader
     * decodes percent escapes when it opens a {@code file:} resource, so it reads {@code %2e%2e} as {@code ..} and
     * {@code %2f} as {@code /}. A URI that is a location, such as one that starts with {@code /WEB-INFfile:} or
     * {@code /grails-app/views/classpath:}, named a file anywhere on disk or on the class path wherever GSPs are
     * loaded from, since the application context, which is always among the loaders, reads it as a location once the
     * view location prefix is removed. A view, template or layout name taken from a request gave that choice to
     * whoever sent the request.</p>
     *
     * <p>The URI is checked as given and, where {@link #removesViewLocationPrefixes()}, with its view location
     * prefixes removed, as {@link #resolveSearchPaths(String)} removes them before looking the URI up: every search
     * path is that URI, or that URI under a directory.</p>
     *
     * @param uri the URI of a view, template or layout
     * @return true if the URI names no page because it reaches outside the directory it is looked up in
     */
    protected boolean reachesAboveRoot(String uri) {
        if (uri == null) {
            return false;
        }
        if (uri.indexOf('%') >= 0) {
            return true;
        }
        return leavesRoot(uri) || (removesViewLocationPrefixes() && leavesRoot(removeViewLocationPrefixes(uri)));
    }

    private static boolean leavesRoot(String uri) {
        return namesLocation(uri) || hasParentSegment(uri);
    }

    /**
     * Whether a resource loader reads the URI as a location of its own, such as {@code file:/x} or
     * {@code classpath:x}, rather than as a path: a URI that does not start with {@code /} or {@code \}, and has a
     * colon in its first segment.
     */
    private static boolean namesLocation(String uri) {
        if (uri.startsWith("/") || uri.startsWith("\\")) {
            return false;
        }
        int colon = uri.indexOf(':');
        if (colon < 0) {
            return false;
        }
        int slash = uri.indexOf('/');
        int backslash = uri.indexOf('\\');
        int separator = slash < 0 ? backslash : (backslash < 0 ? slash : Math.min(slash, backslash));
        return separator < 0 || colon < separator;
    }

    /**
     * Whether {@link #resolveSearchPaths(String)} removes the view location prefixes ({@code /WEB-INF} and
     * {@code grails-app/views}) from a URI before looking it up. A subclass whose search paths keep them, such as one
     * that looks every URI up under a fixed template root, returns {@code false}, so that
     * {@link #reachesAboveRoot(String)} checks the URI only as it is looked up.
     *
     * @return true, unless a subclass looks a URI up with its view location prefixes
     */
    protected boolean removesViewLocationPrefixes() {
        return true;
    }

    /**
     * Whether a {@code ..} segment of the URI climbs above its start. On Windows the file system, and so every
     * resource that resolves a {@code ..} in a URI, separates its segments at {@code /} and {@code \}, so the URI is
     * read that way there, and {@code /book\chapter/../../shared/main} stays where it starts. On Unix a {@code \} may be
     * part of a file name: a resource that cleans its path, as Spring's URL, class path and servlet context resources
     * do, reads {@code a\b} as two directories, but one that opens the path as given, such as a
     * {@link FileSystemResource}, reads it as one, so the URI must stay where it starts read either way. An empty or
     * {@code .} segment is not a directory, so a {@code ..} after one climbs out of the directory before it.
     */
    private static boolean hasParentSegment(String uri) {
        if (File.separatorChar == '\\') {
            return climbsAboveStart(SEPARATORS.split(uri));
        }
        return climbsAboveStart(uri.split("/")) || climbsAboveStart(SEPARATORS.split(uri));
    }

    private static boolean climbsAboveStart(String[] segments) {
        int depth = 0;
        for (String segment : segments) {
            if ("..".equals(segment)) {
                if (depth == 0) {
                    return true;
                }
                depth--;
            }
            else if (!segment.isEmpty() && !".".equals(segment)) {
                depth++;
            }
        }
        return false;
    }

    protected GroovyPageScriptSource findResourceScriptSource(final String uri) {
        List<String> searchPaths = resolveSearchPaths(uri);

        return findResourceScriptPathForSearchPaths(uri, searchPaths);
    }

    protected List<String> resolveSearchPaths(String uri) {
        List<String> searchPaths = null;

        uri = removeViewLocationPrefixes(uri);
        if (warDeployed) {
            if (uri.startsWith(PLUGINS_PATH)) {
                PluginViewPathInfo pathInfo = getPluginViewPathInfo(uri);

                searchPaths = CollectionUtils.newList(
                        GrailsResourceUtils.appendPiecesForUri(GrailsResourceUtils.WEB_INF, PLUGINS_PATH, pathInfo.pluginName, GrailsResourceUtils.VIEWS_DIR_PATH, pathInfo.path),
                        GrailsResourceUtils.appendPiecesForUri(GrailsResourceUtils.WEB_INF, uri),
                        uri);
            } else {
                searchPaths = CollectionUtils.newList(
                        GrailsResourceUtils.appendPiecesForUri(PATH_TO_WEB_INF_VIEWS, uri),
                        uri);
            }
        } else {
            searchPaths = CollectionUtils.newList(
                GrailsResourceUtils.appendPiecesForUri(SLASHED_VIEWS_DIR_PATH, uri),
                GrailsResourceUtils.appendPiecesForUri(PATH_TO_WEB_INF_VIEWS, uri),
                uri);
        }
        return searchPaths;
    }

    @SuppressWarnings("unchecked")
    protected GroovyPageScriptSource findResourceScriptPathForSearchPaths(String uri, List<String> searchPaths) {
        if (isPrecompiledAvailable()) {
            for (String searchPath : searchPaths) {
                String gspClassName = precompiledGspMap.get(searchPath);
                if (gspClassName != null && !reloadedPrecompiledGspClassNames.contains(gspClassName)) {
                    if (LOG.isDebugEnabled()) {
                        LOG.debug(String.format("Found pre-compiled GSP template [%s] for path [%s]", gspClassName, searchPath));
                    }
                    Class<GroovyPage> gspClass = null;
                    try {
                        if (LOG.isDebugEnabled()) {
                            LOG.debug(String.format("Loading GSP template [%s]", gspClassName));
                        }
                        gspClass = (Class<GroovyPage>) Class.forName(gspClassName, true, Thread.currentThread().getContextClassLoader());
                    } catch (ClassNotFoundException e) {
                        LOG.warn("Cannot load class " + gspClassName + ". Resuming on non-precompiled implementation.", e);
                    }
                    if (gspClass != null) {
                        GroovyPageCompiledScriptSource groovyPageCompiledScriptSource = createGroovyPageCompiledScriptSource(uri, searchPath, gspClass);
                        if (LOG.isDebugEnabled()) {
                            LOG.debug(String.format("Returning new GSP script source for class [%s]", gspClassName));
                        }
                        return groovyPageCompiledScriptSource;
                    }
                }
            }
        }

        Resource foundResource = findResource(searchPaths);
        return foundResource == null ? null : new GroovyPageResourceScriptSource(uri, foundResource);
    }

    protected Resource findResource(String uri) {
        return findResource(resolveSearchPaths(uri));
    }

    protected Resource findResource(List<String> searchPaths) {
        Resource foundResource = null;
        Resource resource;
        for (ResourceLoader loader : resourceLoaders) {
            for (String path : searchPaths) {
                resource = loader.getResource(path);
                if (resource != null && resource.exists()) {
                    foundResource = resource;
                    break;
                }
            }
            if (foundResource != null) break;
        }
        return foundResource;
    }

    /**
     * Whether the pages compiled at build time should be used.
     *
     * <p>They are skipped in development so that editing a page takes effect without a restart, and
     * that is decided by whether the application looks like a project on disk. An ahead-of-time
     * image can look like one -- it is a single executable that may be run from anywhere, including
     * the directory it was built in -- but it cannot compile a page at run time, because it cannot
     * define a class at all. Reading the sources there renders nothing, so the compiled pages are
     * used whatever the surroundings suggest.</p>
     *
     * @return whether a page is looked up among the pages compiled at build time
     */
    public boolean isPrecompiledAvailable() {
        if (precompiledGspMap == null || precompiledGspMap.isEmpty()) {
            return false;
        }
        return !isDevelopmentMode() || AotDetector.useGeneratedArtifacts();
    }

    /**
     * Whether the application is being developed, which is decided by whether it looks like a project
     * on disk. Overridable because that is derived from the working directory when the class is
     * loaded, and so cannot be varied any other way.
     */
    protected boolean isDevelopmentMode() {
        return Environment.isDevelopmentMode();
    }

    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        addResourceLoader(applicationContext);
    }

    public void setPluginManager(GrailsPluginManager pluginManager) {
        this.pluginManager = pluginManager;
    }

    public static PluginViewPathInfo getPluginViewPathInfo(String uri) {
        return new PluginViewPathInfo(uri);
    }

    public static class PluginViewPathInfo {
        public String basePath;
        public String pluginName;
        public String path;

        public PluginViewPathInfo(String uri) {
            basePath = uri.substring(PLUGINS_PATH.length(), uri.length());
            int i = basePath.indexOf("/");
            if (i > -1) {
                pluginName = basePath.substring(0, i);
                path = basePath.substring(i, basePath.length());
            }
        }
    }

    public boolean isReloadEnabled() {
        return reloadEnabled;
    }

    public void setReloadEnabled(boolean reloadEnabled) {
        this.reloadEnabled = reloadEnabled;
    }
}
