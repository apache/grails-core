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

package grails.views.resolve

import java.util.regex.Pattern

import groovy.text.Template
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import grails.util.BuildSettings
import grails.views.TemplateResolver
import org.grails.io.support.GrailsResourceUtils

/**
 * A generic TemplateResolver for resolving Groovy templates that are compiled into classes
 *
 * @author Graeme Rocher
 */
@CompileStatic
@Slf4j
class GenericGroovyTemplateResolver implements TemplateResolver {

    /**
     * The base directory to load templates in development mode
     */
    public static final char SLASH_CHAR = '/' as char
    public static final char DOT_CHAR = '.' as char
    public static final char UNDERSCORE_CHAR = '_' as char

    /** The separators Windows reads in a path: {@code /} and {@code \}. */
    private static final Pattern SEPARATORS = Pattern.compile('[/\\\\]')

    File baseDir = BuildSettings.BASE_DIR ? new File(BuildSettings.BASE_DIR, GrailsResourceUtils.VIEWS_DIR_PATH) : null

    /**
     * The base package to load templates as classes in production mode
     */
    String packageName = ''

    /**
     * The class loader to use for template loading in production mode
     */
    ClassLoader classLoader

    /**
     * Resolves a template in {@link #baseDir}. A path may use {@code ..} to name a template elsewhere in that
     * directory, such as {@code /book/../shared/_item.gson}, but a path that reaches above it, such as
     * {@code /book/../../outside.gson}, names no template.
     */
    @Override
    URL resolveTemplate(String path) {
        if (baseDir != null && !reachesAboveBaseDir(path)) {
            def f = new File(baseDir, path)
            if (f.exists()) {
                return f.toURI().toURL()
            }
        }
        return null
    }

    @Override
    Class<? extends Template> resolveTemplateClass(String path) {
        resolveTemplateClass(packageName, path)
    }

    /**
     * Whether a template path reaches above the directory it is resolved in: whether a {@code ..} segment climbs
     * above its start, with its segments separated as the file system that opens the template separates them: by
     * {@code /} on Unix, and by {@code /} and {@code \} on Windows. A {@code \} is part of a file name on Unix, so a
     * directory named {@code a\b} is one directory there, not two. An empty or {@code .} segment is not a directory,
     * so a {@code ..} after one climbs out of the directory before it.
     *
     * <p>In development the base directory is {@code grails-app/views} in the project, and templates are compiled from
     * their files, so a path that reached above it could make any {@code .gson} or {@code .gml} file the process can
     * read render, and run. A view name taken from a request gave that choice to whoever sent the request. JSON views
     * also add the version a request asks for in its {@code Accept-Version} header to the path they look up, so part
     * of a JSON view's path comes from every request.</p>
     *
     * @param path the path of a template
     * @return true if the path names no template because it reaches above the directory it is resolved in
     */
    protected static boolean reachesAboveBaseDir(String path) {
        if (path == null) {
            return false
        }
        return climbsAboveStart(File.separatorChar == ('\\' as char) ? SEPARATORS.split(path) : path.split('/'))
    }

    private static boolean climbsAboveStart(String[] segments) {
        int depth = 0
        for (String segment : segments) {
            if (segment == '..') {
                if (depth == 0) {
                    return true
                }
                depth--
            }
            else if (!segment.isEmpty() && segment != '.') {
                depth++
            }
        }
        return false
    }

    @Override
    Class<? extends Template> resolveTemplateClass(String packageName, String path) {
        String className = resolveTemplateName(packageName, path)
        try {
            log.trace('Attempting to load class [{}] for template [{}]', className, path)
            def cls = classLoader.loadClass(className)
            return (Class<? extends Template>) cls
        } catch (Throwable ignored) {
        }
        return null
    }

    static String resolveTemplateName(String scope, String path) {
        if (path.startsWith(File.separator) || path.startsWith('/')) {
            path = path.substring(1) // remove leading path separator
        }
        path = path.replace(File.separatorChar, UNDERSCORE_CHAR)
        path = path.replace(SLASH_CHAR, UNDERSCORE_CHAR)
        path = path.replace(DOT_CHAR, UNDERSCORE_CHAR)
        if (scope) {
            scope = scope.replaceAll(/[\W\s]/, String.valueOf(UNDERSCORE_CHAR))
            path = "${scope}_${path}"
        }
        return path
    }
}
