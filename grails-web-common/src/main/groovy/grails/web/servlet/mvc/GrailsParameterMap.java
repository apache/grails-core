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
package grails.web.servlet.mvc;

import java.io.UnsupportedEncodingException;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Collection;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.codehaus.groovy.runtime.DefaultGroovyMethods;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.util.MultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import grails.databinding.DataBinder;
import grails.util.TypeConvertingMap;
import org.grails.web.binding.StructuredDateEditor;
import org.grails.web.servlet.mvc.GrailsWebRequest;
import org.grails.web.servlet.mvc.exceptions.ControllerExecutionException;
import org.grails.web.util.WebUtils;

/**
 * A parameter map class that allows mixing of request parameters and controller parameters. If a controller
 * parameter is set with the same name as a request parameter the controller parameter value is retrieved.
 *
 * @author Graeme Rocher
 * @author Lari Hotari
 *
 * @since Oct 24, 2005
 */
@SuppressWarnings({ "rawtypes", "unchecked" })
public class GrailsParameterMap extends TypeConvertingMap implements Cloneable {

    private static final Map<String, String> CACHED_DATE_FORMATS = new ConcurrentHashMap<>();

    // Created when the first date struct is read, which most requests never do
    private Map nestedDateMap;
    private final HttpServletRequest request;

    /**
     * Retained for binary compatibility. Request-body parsing for form-encoded {@code PUT}, {@code PATCH},
     * {@code DELETE} and {@code QUERY} requests is now handled at the servlet layer by Spring's {@code FormContentFilter}
     * (registered by Boot's {@code WebMvcAutoConfiguration}), not by this map.
     */
    public static final String REQUEST_BODY_PARSED = "org.codehaus.groovy.grails.web.REQUEST_BODY_PARSED";

    public static final Object[] EMPTY_ARGS = new Object[0];

    /**
     * Does not populate the GrailsParameterMap from the request but instead uses the supplied values.
     *
     * @param values The values to populate with
     * @param request The request object
     */
    public GrailsParameterMap(Map values, HttpServletRequest request) {
        this.request = request;
        wrappedMap.putAll(values);
    }

    // Takes the map as the storage of this one rather than copying it, for a map that nothing else holds
    private GrailsParameterMap(HttpServletRequest request, LinkedHashMap storage) {
        super(storage);
        this.request = request;
    }

    /**
     * Creates a GrailsParameterMap populating from the given request object
     * @param request The request object
     */
    public GrailsParameterMap(HttpServletRequest request) {
        this.request = request;
        // Request parameters (including form-encoded PUT/PATCH/DELETE/QUERY bodies parsed at the servlet
        // layer by Spring's FormContentFilter) are read straight from the request parameter map.
        // updateNestedKeys only reads this map, so the servlet's own is used directly and copied only when
        // there is something to merge into it. Read tolerantly because a multipart body the container
        // refuses to parse fails every parameter read - see WebUtils.readParameterMap.
        Map requestMap = WebUtils.readParameterMap(request);

        // This is the outermost request, so the multipart request is found through its wrapper chain.
        MultipartHttpServletRequest multipartRequest = WebUtils.resolveMultipartRequest(request);
        if (multipartRequest != null) {
            // A container need not publish a multipart body's text fields through the request's own
            // parameter map, which is why Spring's wrapper merges them into its. This request need not be
            // that wrapper, so the same merge happens here, without displacing the request's own values.
            Map<String, String[]> multipartParameters = WebUtils.readParameterMap(multipartRequest);
            boolean mergeParameters = !multipartParameters.isEmpty() &&
                    !requestMap.keySet().containsAll(multipartParameters.keySet());

            MultiValueMap<String, MultipartFile> fileMap = multipartRequest.getMultiFileMap();
            if (mergeParameters || !fileMap.isEmpty()) {
                requestMap = new LinkedHashMap(requestMap);
            }
            if (mergeParameters) {
                for (Entry<String, String[]> entry : multipartParameters.entrySet()) {
                    requestMap.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
            for (Entry<String, List<MultipartFile>> entry : fileMap.entrySet()) {
                List<MultipartFile> value = entry.getValue();
                if (value.size() == 1) {
                    requestMap.put(entry.getKey(), value.get(0));
                }
                else {
                    requestMap.put(entry.getKey(), value);
                }
            }
        }

        updateNestedKeys(requestMap);
    }

    @Override
    public Object clone() {
        if (wrappedMap.isEmpty()) {
            return new GrailsParameterMap(request, new LinkedHashMap());
        } else {
            LinkedHashMap clonedMap = new LinkedHashMap(wrappedMap);
            // deep clone nested entries
            for (Iterator it = clonedMap.entrySet().iterator(); it.hasNext();) {
                Map.Entry entry = (Map.Entry) it.next();
                if (entry.getValue() instanceof GrailsParameterMap) {
                    entry.setValue(((GrailsParameterMap) entry.getValue()).clone());
                }
            }
            return new GrailsParameterMap(request, clonedMap);
        }
    }

    public void addParametersFrom(GrailsParameterMap otherMap) {
        wrappedMap.putAll((GrailsParameterMap) otherMap.clone());
    }

    /**
     * Returns the request this map was populated from.
     *
     * <p>Deliberately not named {@code getRequest()}. This class implements {@link Map}, and a
     * JavaBean accessor on a map shadows the map entry of the same name, which made a request
     * parameter named {@code request} unreadable and unwritable. See
     * {@link grails.util.AbstractTypeConvertingMap} for the rule.
     *
     * @return the request, never {@code null} for a map created from a request
     * @since 8.0
     */
    public HttpServletRequest request() {
        return request;
    }

    @Override
    public Object get(Object key) {
        // removed test for String key because there
        // should be no limitations on what you shove in or take out
        Object returnValue = null;
        if (nestedDateMap != null && nestedDateMap.containsKey(key)) {
            returnValue = nestedDateMap.get(key);
        } else {
            returnValue = wrappedMap.get(key);
            if (returnValue instanceof String[]) {
                String[] valueArray = (String[]) returnValue;
                if (valueArray.length == 1) {
                    returnValue = valueArray[0];
                } else {
                    returnValue = valueArray;
                }
            }
            else if (returnValue == null && (key instanceof Collection)) {
                return DefaultGroovyMethods.subMap(wrappedMap, (Collection) key);
            }
        }
        return returnValue;
    }

    @Override
    public Object put(Object key, Object value) {
        if (value instanceof CharSequence) value = value.toString();
        if (key instanceof CharSequence) key = key.toString();
        if (nestedDateMap != null) nestedDateMap.remove(key);
        Object returnValue = wrappedMap.put(key, value);
        if (key instanceof String) {
            String keyString = (String) key;
            if (keyString.indexOf(".") > -1) {
                processNestedKeys(this, keyString, keyString, wrappedMap);
            }
        }
        return returnValue;
    }

    @Override
    public Object remove(Object key) {
        if (nestedDateMap != null) {
            nestedDateMap.remove(key);
        }
        return wrappedMap.remove(key);
    }

    @Override
    public void putAll(Map map) {
        for (Object entryObj : map.entrySet()) {
            Map.Entry entry = (Map.Entry) entryObj;
            put(entry.getKey(), entry.getValue());
        }
    }

    /**
     * Obtains a date for the parameter name using the default format
     *
     * @param name The name of the parameter
     * @return A date or null
     */
    @Override
    public Date getDate(String name) {
        Object returnValue = wrappedMap.get(name);
        if ("date.struct".equals(returnValue)) {
            returnValue = lazyEvaluateDateParam(name);
            if (nestedDateMap == null) {
                nestedDateMap = new LinkedHashMap();
            }
            nestedDateMap.put(name, returnValue);
            return (Date) returnValue;
        }
        Date date = super.getDate(name);
        if (date == null) {
            // try lookup format from messages.properties
            String format = lookupFormat(name);
            if (format != null) {
                return getDate(name, format);
            }
        }
        return date;
    }

    /**
     * Converts this parameter map into a query String. Note that this will flatten nested keys separating them with the
     * . character and URL encode the result
     *
     * @return A query String starting with the ? character
     */
    public String toQueryString() {
        String encoding = request.getCharacterEncoding();
        try {
            return WebUtils.toQueryString(this, encoding);
        }
        catch (UnsupportedEncodingException e) {
            throw new ControllerExecutionException("Unable to convert parameter map [" + this +
                 "] to a query string: " + e.getMessage(), e);
        }
    }

    private String lookupFormat(String name) {
        String format = CACHED_DATE_FORMATS.get(name);
        if (format == null) {
            GrailsWebRequest webRequest = GrailsWebRequest.lookup(request);
            if (webRequest != null) {
                MessageSource messageSource = webRequest.getApplicationContext();
                if (messageSource != null) {
                    format = messageSource.getMessage("date." + name + ".format", EMPTY_ARGS, webRequest.getLocale());
                    if (format != null) {
                        CACHED_DATE_FORMATS.put(name, format);
                    }
                }
            }
        }
        return format;
    }

    protected void updateNestedKeys(Map keys) {
        if (keys.isEmpty()) {
            return;
        }
        for (Object keyObject : keys.keySet()) {
            String key = (String) keyObject;
            Object paramValue = getParameterValue(keys, key);
            wrappedMap.put(key, paramValue);
            processNestedKeys(keys, key, key, wrappedMap);
        }
    }

    private Date lazyEvaluateDateParam(Object key) {
        // parse date structs automatically
        Map dateParams = new LinkedHashMap();
        for (Object entryObj : entrySet()) {
            Map.Entry entry = (Map.Entry) entryObj;
            Object entryKey = entry.getKey();
            if (entryKey instanceof String) {
                String paramName = (String) entryKey;
                final String prefix = key + "_";
                if (paramName.startsWith(prefix)) {
                    dateParams.put(paramName.substring(prefix.length(), paramName.length()), entry.getValue());
                }
            }
        }

        DateFormat dateFormat = new SimpleDateFormat(DataBinder.DEFAULT_DATE_FORMAT,
                LocaleContextHolder.getLocale());
        StructuredDateEditor editor = new StructuredDateEditor(dateFormat, true);
        try {
            return (Date) editor.assemble(Date.class, dateParams);
        }
        catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Object getParameterValue(Map requestMap, String key) {
        Object paramValue = requestMap.get(key);
        if (paramValue instanceof String[]) {
            if (((String[]) paramValue).length == 1) {
                paramValue = ((String[]) paramValue)[0];
            }
        }
        return paramValue;
    }

    /*
     * Builds up a multi dimensional hash structure from the parameters so that nested keys such as
     * "book.author.name" can be addressed like params['author'].name
     *
     * This also allows data binding to occur for only a subset of the properties in the parameter map.
     */
    private void processNestedKeys(Map requestMap, String key, String nestedKey, Map nestedLevel) {
        final int nestedIndex = nestedKey.indexOf('.');
        if (nestedIndex == -1) {
            return;
        }

        // We have at least one sub-key, so extract the first element
        // of the nested key as the prfix. In other words, if we have
        // 'nestedKey' == "a.b.c", the prefix is "a".
        String nestedPrefix = nestedKey.substring(0, nestedIndex);
        boolean prefixedByUnderscore = false;

        // Use the same prefix even if it starts with an '_'
        if (nestedPrefix.startsWith("_")) {
            prefixedByUnderscore = true;
            nestedPrefix = nestedPrefix.substring(1);
        }
        // Let's see if we already have a value in the current map for the prefix.
        Object prefixValue = nestedLevel.get(nestedPrefix);
        if (prefixValue == null) {
            // No value. So, since there is at least one sub-key,
            // we create a sub-map for this prefix.

            prefixValue = new GrailsParameterMap(new LinkedHashMap(), request);
            nestedLevel.put(nestedPrefix, prefixValue);
        }

        // If the value against the prefix is a map, then we store the sub-keys in that map.
        if (!(prefixValue instanceof Map)) {
            return;
        }

        Map nestedMap = (Map) prefixValue;
        if (nestedIndex < nestedKey.length() - 1) {
            String remainderOfKey = nestedKey.substring(nestedIndex + 1, nestedKey.length());
            // GRAILS-2486 Cascade the '_' prefix in order to bind checkboxes properly
            if (prefixedByUnderscore) {
                remainderOfKey = '_' + remainderOfKey;
            }
            nestedMap.put(remainderOfKey, getParameterValue(requestMap, key));
            if (!(nestedMap instanceof GrailsParameterMap) && remainderOfKey.indexOf('.') > -1) {
                processNestedKeys(requestMap, remainderOfKey, remainderOfKey, nestedMap);
            }
        }
    }
}
