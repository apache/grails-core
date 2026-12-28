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
package grails.plugin.springsecurity.web.filter

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import jakarta.servlet.http.HttpServletRequest

/**
 * Tells whether a request is for the login form, whose url is configured as a path or as an absolute url.
 */
@CompileStatic
@PackageScope
class LoginFormMatcher {

    /**
     * The login form url is a path of the application, or an absolute url, which Spring Security's login entry point accepts as
     * well. The request has reached this application, so its path is enough to tell whether it is the login form: only the
     * path of the url is compared, without its query or fragment, and a scheme, host or port that the request reports
     * are not, as behind a proxy that does not forward them they differ from the public url. The path of an absolute url
     * includes the context path.
     */
    static boolean matches(HttpServletRequest request, String loginFormUrl) {
        if (!loginFormUrl) {
            return false
        }
        String lower = loginFormUrl.toLowerCase(Locale.ROOT)
        if (lower.startsWith('http://') || lower.startsWith('https://')) {
            URI form
            try {
                form = new URI(loginFormUrl)
            }
            catch (URISyntaxException ignored) {
                return false
            }
            // the path the browser sends has no dot segments, so the configured one has none either
            return request.requestURI == (withoutDotSegments(form.rawPath ?: '/') ?: '/')
        }
        request.requestURI == request.contextPath + withoutDotSegments(withoutQueryAndFragment(loginFormUrl))
    }

    /**
     * The path as a browser sends it: a segment of one or two dots is removed, with the segment before it for two, and a
     * {@code ..} at the root stays at the root. A browser reads {@code %2e} as a dot, in either case, so {@code %2e%2e},
     * {@code .%2E} and the like are dot segments too.
     */
    private static String withoutDotSegments(String path) {
        String[] segments = path.split('/', -1)
        List<String> kept = []
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i]
            String dots = segment.toLowerCase(Locale.ROOT).replace('%2e', '.')
            boolean last = i == segments.length - 1
            if (dots == '.' || dots == '..') {
                if (dots == '..' && kept.size() > 1) {
                    kept.remove(kept.size() - 1)
                }
                if (last) {
                    kept.add('')
                }
            }
            else {
                kept.add(segment)
            }
        }
        kept.join('/')
    }

    private static String withoutQueryAndFragment(String url) {
        int end = url.length()
        ['?', '#'].each { String mark ->
            int at = url.indexOf(mark)
            if (at >= 0 && at < end) {
                end = at
            }
        }
        url.substring(0, end)
    }
}
