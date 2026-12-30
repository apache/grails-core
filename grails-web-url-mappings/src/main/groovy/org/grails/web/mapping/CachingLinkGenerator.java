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
package org.grails.web.mapping;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;

import groovy.lang.ExpandoMetaClass;
import groovy.lang.GroovyInterceptable;
import groovy.lang.MetaClass;
import groovy.lang.MetaClassImpl;
import org.codehaus.groovy.reflection.CachedMethod;
import org.codehaus.groovy.runtime.DefaultGroovyMethods;
import org.codehaus.groovy.runtime.GroovyCategorySupport;
import org.codehaus.groovy.runtime.InvokerHelper;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import org.springframework.util.ReflectionUtils;

import grails.web.mapping.LinkGenerator;
import grails.web.mapping.UrlMapping;
import grails.web.servlet.mvc.GrailsParameterMap;
import org.grails.web.servlet.mvc.GrailsWebRequest;

/**
 * A link generator that uses a LRU cache to cache generated links.
 *
 * @since 2.0
 * @author Graeme Rocher
 */
@SuppressWarnings("rawtypes")
public class CachingLinkGenerator extends DefaultLinkGenerator {

    private static final int MAX_SIZE = 5000;
    public static final String LINK_PREFIX = "link";
    public static final String RESOURCE_PREFIX = "resource";
    public static final String USED_ATTRIBUTES_SUFFIX = "-used-attributes";
    public static final String EMPTY_MAP_STRING = "[:]";
    private static final String OPENING_BRACKET = "[";
    private static final String CLOSING_BRACKET = "]";
    private static final String COMMA_SEPARATOR = ", ";
    private static final String KEY_VALUE_SEPARATOR = ":";
    private static final String THIS_MAP = "(this Map)";

    private static final int KEY_CAPACITY = 256;

    /**
     * The {@code ident()} method that domain classes have, or {@code null} for a class without one that can be
     * called directly.
     */
    private static final ClassValue<Method> IDENT_METHOD = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            try {
                Method method = type.getMethod("ident");
                return Modifier.isPublic(method.getDeclaringClass().getModifiers()) ? method : null;
            } catch (NoSuchMethodException e) {
                return null;
            }
        }
    };

    private Cache<String, Object> linkCache;

    /** Whether a subclass renders the keys itself, so that its {@link #makeKey} has to be called for each. */
    private final boolean makeKeyOverridden = ReflectionUtils.findMethod(getClass(), "makeKey", String.class, Map.class)
            .getDeclaringClass() != CachingLinkGenerator.class;

    public CachingLinkGenerator(String serverBaseURL, String contextPath) {
        super(serverBaseURL, contextPath);
        this.linkCache = createDefaultCache();
    }

    public CachingLinkGenerator(String serverBaseURL) {
        super(serverBaseURL);
        this.linkCache = createDefaultCache();
    }

    @Override
    public String link(Map attrs, String encoding) {
        if (!isCacheable(attrs)) {
            return super.link(attrs, encoding);
        }

        // The encoding decides how the link's parameters are escaped, so a link is cached per encoding.
        final String key = appendLinkKey(new StringBuilder(KEY_CAPACITY), attrs)
                .append("encoding[").append(encoding).append(CLOSING_BRACKET).toString();
        Object resourceLink = linkCache.getIfPresent(key);
        if (resourceLink == null) {
            resourceLink = super.link(attrs, encoding);
            linkCache.put(key, resourceLink);
        }
        return resourceLink.toString();
    }

    /**
     * The key a link is cached under: its attributes, as {@link #makeKey} renders them, and what it resolves
     * to, which can depend on the request it is generated in. The resolution is appended here rather than in
     * {@code makeKey}, so a subclass that overrides {@code makeKey}, as the asset pipeline plugin's
     * {@code AssetSupportingCachingLinkGenerator} does, still keys each link on it.
     */
    String linkKey(Map attrs) {
        return appendLinkKey(new StringBuilder(KEY_CAPACITY), attrs).toString();
    }

    private StringBuilder appendLinkKey(StringBuilder key, Map attrs) {
        if (makeKeyOverridden) {
            key.append(makeKey(LINK_PREFIX, attrs));
        } else {
            appendKey(key, LINK_PREFIX, attrs);
        }
        appendResolvedLinkKey(key, attrs);
        return key;
    }

    protected boolean isCacheable(Map attrs) {
        if (attrs.get(LinkGenerator.ATTRIBUTE_PARAMS) instanceof GrailsParameterMap) {
            return false;
        }
        Object urlAttr = attrs.get(ATTRIBUTE_URL);
        if (urlAttr instanceof Map) {
            return isCacheable((Map) urlAttr);
        }

        return attrs.get(UrlMapping.CONTROLLER) != null ||
                attrs.get(UrlMapping.ACTION) != null ||
                urlAttr != null ||
                attrs.get(ATTRIBUTE_URI) != null;
    }

    // Based on DGM toMapString, but with StringBuilder instead of StringBuffer
    protected void appendMapKey(StringBuilder buffer, Map<String, Object> params) {
        if (params == null || params.isEmpty()) {
            buffer.append(EMPTY_MAP_STRING);
            buffer.append(OPENING_BRACKET);
        } else {
            buffer.append(OPENING_BRACKET);
            boolean first = true;
            for (Object o : params.entrySet()) {
                Map.Entry entry = (Map.Entry) o;
                Object value = entry.getValue();
                if (value == null) continue;
                first = appendCommaIfNotFirst(buffer, first);
                Object key = entry.getKey();
                if (RESOURCE_PREFIX.equals(key)) {
                    value = getCacheKeyValueForResource(value);
                }
                appendKeyValue(buffer, params, key, value);
            }
        }
        buffer.append(CLOSING_BRACKET);
    }

    protected String getCacheKeyValueForResource(Object o) {
        StringBuilder builder = new StringBuilder(o.getClass().getName());
        builder.append("->");
        Object idValue = null;
        if (!(o instanceof CharSequence) && !(o instanceof Class)) {
            Method ident = IDENT_METHOD.get(o.getClass());
            MetaClass metaClass = InvokerHelper.getMetaClass(o);
            if (ident != null && usesDeclaredIdent(o, metaClass)) {
                idValue = ReflectionUtils.invokeMethod(ident, o);
            } else if (ident != null || metaClass.getMetaMethod("ident", InvokerHelper.EMPTY_ARGS) != null) {
                idValue = InvokerHelper.invokeMethod(o, "ident", InvokerHelper.EMPTY_ARGS);
            }
        }
        if (idValue != null) {
            builder.append(idValue.toString());
        } else {
            builder.append(o);
        }
        return builder.toString();
    }

    // The URL calls ident() through Groovy. Check the instance on every lookup, as a metaclass
    // can change after the Java method has been cached, including on just one instance, or a
    // Groovy category can be active on the current thread.
    private static boolean usesDeclaredIdent(Object resource, MetaClass metaClass) {
        if (resource instanceof GroovyInterceptable || GroovyCategorySupport.hasCategoryInCurrentThread()) {
            return false;
        }
        if (metaClass.getClass() == MetaClassImpl.class) {
            return true;
        }
        return metaClass.getClass() == ExpandoMetaClass.class &&
                !((ExpandoMetaClass) metaClass).hasCustomInvokeMethod() &&
                metaClass.getMetaMethod("ident", InvokerHelper.EMPTY_ARGS) instanceof CachedMethod;
    }

    private boolean appendCommaIfNotFirst(StringBuilder buffer, boolean first) {
        if (first) {
            first = false;
        } else {
            buffer.append(COMMA_SEPARATOR);
        }
        return first;
    }

    protected void appendKeyValue(StringBuilder buffer, Map map, Object key, Object value) {
        buffer.append(key)
              .append(KEY_VALUE_SEPARATOR);
        if (value == map) {
            buffer.append(THIS_MAP);
        } else if (value instanceof String) {
            buffer.append((String) value);
        } else if (value instanceof Long || value instanceof Integer) {
            buffer.append(((Number) value).longValue());
        } else if (value instanceof Boolean) {
            buffer.append(((Boolean) value).booleanValue());
        } else {
            buffer.append(DefaultGroovyMethods.toString(value));
        }
    }

    @Override
    public String resource(Map attrs) {
        final String key = makeKey(RESOURCE_PREFIX, attrs);
        Object resourceLink = linkCache.getIfPresent(key);
        if (resourceLink == null) {
            resourceLink = super.resource(attrs);
            linkCache.put(key, resourceLink);
        }
        return resourceLink.toString();
    }

    protected String makeKey(String prefix, Map attrs) {
        StringBuilder sb = new StringBuilder(KEY_CAPACITY);
        appendKey(sb, prefix, attrs);
        return sb.toString();
    }

    private void appendKey(StringBuilder sb, String prefix, Map attrs) {
        sb.append(prefix);
        if (getConfiguredServerBaseURL() == null && isAbsolute(attrs)) {
            if (attrs.get(ATTRIBUTE_BASE) != null) {
                sb.append(attrs.get(ATTRIBUTE_BASE));
            } else {
                GrailsWebRequest webRequest = GrailsWebRequest.lookup();
                if (webRequest != null) {
                    sb.append(webRequest.getBaseUrl());
                }
            }
        }
        appendMapKey(sb, attrs);
    }

    private Cache<String, Object> createDefaultCache() {
        return Caffeine.newBuilder()
                                .maximumSize(MAX_SIZE)
                                .build();
    }

    public void clearCache() {
        linkCache.invalidateAll();
        resetControllerNamespaceCache();
    }
}
