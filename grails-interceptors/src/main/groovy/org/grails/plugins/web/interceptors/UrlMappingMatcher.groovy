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
package org.grails.plugins.web.interceptors

import java.util.regex.Pattern

import groovy.transform.CompileStatic
import org.codehaus.groovy.util.HashCodeHelper

import org.springframework.util.AntPathMatcher

import grails.artefact.Interceptor
import grails.interceptors.Matcher
import grails.web.mapping.UrlMappingInfo

/**
 * Used to match {@link UrlMappingInfo} instance by {@link grails.artefact.Interceptor} instances
 *
 * <p>URI patterns are matched against the path passed to {@link #doesMatch(String, UrlMappingInfo, String, String)}
 * as-is. {@link grails.artefact.Interceptor#doesMatch(jakarta.servlet.http.HttpServletRequest)} passes the decoded,
 * application-relative path that URL mappings route on, so this class must not decode or remove matrix parameters
 * again: that would match a different path than the one dispatched ({@code /health%3Bx} is dispatched as
 * {@code /health;x}, not as {@code /health}).
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@CompileStatic
class UrlMappingMatcher implements Matcher {

    public static Pattern WILD_CARD_PATTERN = ~/.*/

    /** The wildcard an unspecified criterion has, which matches any value, so no value is read or matched for it. */
    private static final Pattern MATCH_ANY = WILD_CARD_PATTERN

    /** The characters that give a regular expression a meaning other than its own text. */
    private static final String REGEX_METACHARACTERS = '\\^$.|?*+()[]{}'

    protected Pattern controllerRegex = WILD_CARD_PATTERN
    protected Pattern actionRegex = WILD_CARD_PATTERN
    protected Pattern namespaceRegex = WILD_CARD_PATTERN
    protected Pattern methodRegex = WILD_CARD_PATTERN

    protected List<Exclude> excludes = []
    protected Interceptor interceptor
    protected List<String> uriPatterns = []
    protected List<String> uriExcludePatterns = []
    protected AntPathMatcher pathMatcher = new AntPathMatcher()
    protected boolean matchAll = false

    UrlMappingMatcher(Interceptor interceptor) {
        this.interceptor = interceptor
    }

    boolean doesMatch(String uri, UrlMappingInfo info) {
        return doesMatch(uri, info, null)
    }

    boolean doesMatch(String uri, UrlMappingInfo info, String method) {
        doesMatch(uri, info, method, null)
    }

    @Override
    boolean doesMatch(String uri, UrlMappingInfo info, String method, String contextPath) {
        boolean hasUriPatterns = !uriPatterns.isEmpty()

        boolean isExcluded = this.isExcluded(uri, info, contextPath)
        if (matchAll && !isExcluded) return true

        if (!isExcluded) {
            if (hasUriPatterns) {
                for (pattern in uriPatterns) {
                    if (matchesPattern(pattern, uri, contextPath)) {
                        return true
                    }
                }
            } else if (info != null) {
                if (doesMatchInternal(info, method)) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Whether matching reads the path of the request: where it does not, as for a matcher of controllers and actions,
     * the path need not be resolved. A subclass may read it in any case.
     *
     * @return whether {@link #doesMatch(String, UrlMappingInfo, String, String)} reads its {@code uri}
     */
    boolean isUriRequired() {
        return getClass() != UrlMappingMatcher || !uriPatterns.isEmpty() || !uriExcludePatterns.isEmpty()
    }

    protected boolean isExcluded(String uri, UrlMappingInfo info) {
        isExcluded(uri, info, null)
    }

    protected boolean isExcluded(String uri, UrlMappingInfo info, String contextPath) {
        if (!uriExcludePatterns.isEmpty()) {
            for (pattern in uriExcludePatterns) {
                if (matchesPattern(pattern, uri, contextPath)) {
                    return true
                }
            }
        }
        if (info != null && !excludes.isEmpty()) {
            for (exclude in excludes) {
                if (exclude.isExcluded(info)) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Matches the pattern against the application-relative path. A pattern that begins with the context path is
     * also accepted with the context path removed, so interceptors written against a context-prefixed URI
     * (issue 10857) keep working. The path itself is never re-prefixed with the context path, so a pattern such as
     * <code>/*&#47;*</code> only matches paths with two segments inside the application.
     */
    private boolean matchesPattern(String pattern, String path, String contextPath) {
        if (pathMatcher.match(pattern, path)) {
            return true
        }
        if (contextPath && contextPath != '/' && (pattern == contextPath || pattern.startsWith(contextPath + '/'))) {
            return pathMatcher.match(pattern.substring(contextPath.length()) ?: '/', path)
        }
        false
    }

    protected boolean doesMatchInternal(UrlMappingInfo info, String method) {
        (info != null &&
            (controllerRegex.is(MATCH_ANY) || matchesValue(controllerRegex, info.controllerName)) &&
            (actionRegex.is(MATCH_ANY) || matchesValue(actionRegex, info.actionName)) &&
            (namespaceRegex.is(MATCH_ANY) || matchesValue(namespaceRegex, info.namespace)) &&
            (methodRegex.is(MATCH_ANY) || matchesValue(methodRegex, method != null && !method.isEmpty() ? method : info.httpMethod)))
    }

    /**
     * Whether a criterion matches a value, as {@code ==~} does, with {@code null} matched as the empty string. A
     * criterion that is only the text it matches, as a name is, is compared with the value without a matcher.
     */
    private static boolean matchesValue(Pattern regex, String value) {
        String candidate = value != null ? value : ''
        return isLiteral(regex) ? regex.pattern().equals(candidate) : regex.matcher(candidate).matches()
    }

    private static boolean isLiteral(Pattern regex) {
        // flags, such as CASE_INSENSITIVE, change what the text of an expression matches
        if (regex.flags() != 0) {
            return false
        }
        String expression = regex.pattern()
        int length = expression.length()
        for (int i = 0; i < length; i++) {
            if (REGEX_METACHARACTERS.indexOf((int) expression.charAt(i)) >= 0) {
                return false
            }
        }
        return true
    }

    @Override
    Matcher matchAll() {
        matchAll = true
        return this
    }

    @Override
    Matcher matches(Map arguments) {
        if (arguments.uri) {
            uriPatterns << arguments.uri.toString()
        }
        else {
            controllerRegex = regexMatch(arguments, 'controller')
            actionRegex = regexMatch(arguments, 'action')
            namespaceRegex = regexMatch(arguments, 'namespace')
            methodRegex = regexMatch(arguments, 'method')
        }
        return this
    }

    @Override
    Matcher excludes(Map arguments) {
        if (arguments.uri) {
            uriExcludePatterns << arguments.uri.toString()
        }
        else {
            def exclude = new MapExclude()
            exclude.controllerExcludesRegex = regexMatch(arguments, 'controller', null)
            exclude.actionExcludesRegex = regexMatch(arguments, 'action', null)
            exclude.namespaceExcludesRegex = regexMatch(arguments, 'namespace', null)
            exclude.methodExcludesRegex = regexMatch(arguments, 'method', null)
            excludes << exclude
        }
        return this
    }

    @Override
    Matcher except(Map arguments) {
        excludes(arguments)
    }

    @Override
    Matcher excludes(Closure<Boolean> condition) {
        excludes << new ClosureExclude(interceptor, condition)
        return this
    }

    @Override
    boolean isExclude() {
        return excludes || uriExcludePatterns
    }

    private Pattern regexMatch(Map arguments, String type, Pattern defaultPattern = WILD_CARD_PATTERN) {
        def value = arguments.get(type)
        if (!value) return defaultPattern
        if (value instanceof Pattern) {
            return (Pattern) value
        }
        else {
            def str = value.toString()
            if (str == '*') return defaultPattern
            else {
                return Pattern.compile(str)
            }
        }
    }

    static interface Exclude {
        boolean isExcluded(UrlMappingInfo info)
    }

    static class ClosureExclude implements Exclude {
        Interceptor interceptor
        Closure<Boolean> callable

        ClosureExclude(Interceptor interceptor, Closure<Boolean> callable) {
            this.interceptor = interceptor
            this.callable = callable
        }

        @Override
        boolean isExcluded(UrlMappingInfo info) {
            if (callable != null) {
                callable.delegate = interceptor
                return callable.call()
            }
            return false
        }
    }

    static class MapExclude implements Exclude {
        Pattern controllerExcludesRegex
        Pattern actionExcludesRegex
        Pattern namespaceExcludesRegex
        Pattern methodExcludesRegex
        @Override
        boolean isExcluded(UrlMappingInfo info) {
            (controllerExcludesRegex == null || matchesValue(controllerExcludesRegex, info.controllerName)) &&
                    (actionExcludesRegex == null || matchesValue(actionExcludesRegex, info.actionName)) &&
                    (namespaceExcludesRegex == null || matchesValue(namespaceExcludesRegex, info.namespace)) &&
                    (methodExcludesRegex == null || matchesValue(methodExcludesRegex, info.httpMethod))
        }
    }

    protected int hashCode(UrlMappingInfo info) {
        int hash = HashCodeHelper.initHash()
        hash = HashCodeHelper.updateHash(hash, interceptor)
        hash = HashCodeHelper.updateHash(hash, info)
        return hash
    }
}
