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

package grails.plugin.json.view.api.internal

import java.beans.PropertyDescriptor
import java.lang.reflect.ParameterizedType

import groovy.transform.CompileStatic
import groovy.transform.InheritConstructors
import org.codehaus.groovy.runtime.StackTraceUtils

import org.springframework.http.HttpMethod
import org.springframework.util.ReflectionUtils

import grails.plugin.json.builder.JsonOutput
import grails.plugin.json.view.JsonViewGenerator
import grails.plugin.json.view.api.JsonView
import grails.rest.Link
import grails.util.TypeConvertingMap
import grails.views.api.http.Parameters
import grails.views.api.internal.DefaultGrailsViewHelper
import grails.views.mvc.http.DelegatingParameters
import grails.views.utils.ViewUtils
import org.grails.core.util.IncludeExcludeSupport
import org.grails.datastore.gorm.GormEnhancer
import org.grails.datastore.mapping.model.MappingFactory
import org.grails.datastore.mapping.model.PersistentEntity

@CompileStatic
@InheritConstructors
class DefaultJsonViewHelper extends DefaultGrailsViewHelper {

    public static final String PAGINATION_SORT = 'sort'
    public static final String PAGINATION_ORDER = 'order'
    public static final String PAGINATION_MAX = 'max'
    public static final String PAGINATION_OFFSET = 'offset'
    public static final String PAGINATION_TOTAL = 'total'
    public static final String PAGINATION_RESROUCE = 'resource'
    public static final List<String> DEFAULT_EXCLUDES = ['class', 'metaClass', 'properties']
    public static final List<String> DEFAULT_VALIDATEABLE_EXCLUDES = DEFAULT_EXCLUDES + ['errors']
    public static final List<String> DEFAULT_GORM_EXCLUDES = DEFAULT_VALIDATEABLE_EXCLUDES + ['version', 'attached', 'dirty']

    /**
     * Marks an include and exclude support that was neither used nor set yet, since null can be set. Never exposed.
     */
    private static final IncludeExcludeSupport<String> UNINITIALIZED_SUPPORT = new IncludeExcludeSupport<String>()

    /**
     * The expand parameter
     */
    String EXPAND = 'expand'

    /**
     * The associations parameter
     */
    String ASSOCIATIONS = 'associations'

    protected static final Set<String> TO_STRING_TYPES = Collections.singleton('org.bson.types.ObjectId')

    private JsonOutput.JsonWritable nullOutput

    IncludeExcludeSupport<String> simpleIncludeExcludeSupport = UNINITIALIZED_SUPPORT
    IncludeExcludeSupport<String> validateableIncludeExcludeSupport = UNINITIALIZED_SUPPORT
    IncludeExcludeSupport<String> includeExcludeSupport = UNINITIALIZED_SUPPORT

    /**
     * @return the writable that writes null, which is mutable and therefore belongs to this helper alone
     */
    protected JsonOutput.JsonWritable getNULL_OUTPUT() {
        if (this.nullOutput == null) {
            this.nullOutput = new JsonOutput.JsonWritable() {
                @Override
                Writer writeTo(Writer out) throws IOException {
                    out.write(JsonOutput.NULL_VALUE)
                    return out
                }
            }
        }
        return this.nullOutput
    }

    IncludeExcludeSupport<String> getSimpleIncludeExcludeSupport() {
        if (this.simpleIncludeExcludeSupport.is(UNINITIALIZED_SUPPORT)) {
            this.simpleIncludeExcludeSupport = createIncludeExcludeSupport(DEFAULT_EXCLUDES)
        }
        return this.simpleIncludeExcludeSupport
    }

    IncludeExcludeSupport<String> getValidateableIncludeExcludeSupport() {
        if (this.validateableIncludeExcludeSupport.is(UNINITIALIZED_SUPPORT)) {
            this.validateableIncludeExcludeSupport = createIncludeExcludeSupport(DEFAULT_VALIDATEABLE_EXCLUDES)
        }
        return this.validateableIncludeExcludeSupport
    }

    IncludeExcludeSupport<String> getIncludeExcludeSupport() {
        if (this.includeExcludeSupport.is(UNINITIALIZED_SUPPORT)) {
            this.includeExcludeSupport = createIncludeExcludeSupport(DEFAULT_GORM_EXCLUDES)
        }
        return this.includeExcludeSupport
    }

    /**
     * The excludes are copied, so that adding to those of one view does not change those of others
     */
    private static IncludeExcludeSupport<String> createIncludeExcludeSupport(List<String> defaultExcludes) {
        new DefaultJsonViewIncludeExcludeSupport(null, new ArrayList<String>(defaultExcludes))
    }

    List<String> getIncludes(Map arguments) {
        ViewUtils.getStringListFromMap(IncludeExcludeSupport.INCLUDES_PROPERTY, arguments, null)
    }

    List<String> getExcludes(Map arguments) {
        ViewUtils.getStringListFromMap(IncludeExcludeSupport.EXCLUDES_PROPERTY, arguments)
    }

    Boolean getRenderNulls(Map arguments) {
        ViewUtils.getBooleanFromMap('renderNulls', arguments, false)
    }

    protected PersistentEntity findEntity(Object object) {
        // A Hibernate proxy reports its generated subclass (e.g. Player$HibernateProxy$xxx) from
        // getClass(), which is not a registered persistent entity. Resolve the real entity class
        // by unwrapping the proxy first, otherwise the proxy renders as a plain POGO (losing its
        // id) instead of as a domain entity.
        def proxyHandler = ((JsonView) view)?.proxyHandler
        Object target = (proxyHandler != null && proxyHandler.isProxy(object)) ? proxyHandler.unwrapIfProxy(object) : object
        def clazz = (target != null ? target : object).getClass()
        try {
            return GormEnhancer.findEntity(clazz)
        } catch (Throwable e) {
            return ((JsonView) view)?.mappingContext?.getPersistentEntity(clazz.name)
        }
    }

    protected Class getGenericType(Class declaringClass, PropertyDescriptor descriptor) {
        def field = ReflectionUtils.findField(declaringClass, descriptor.getName())
        if (field != null) {

            def type = field.genericType
            if (type instanceof ParameterizedType) {
                def args = ((ParameterizedType) type).getActualTypeArguments()
                if (args.length > 0) {
                    def t = args[0]
                    if (t instanceof Class) {
                        return (Class) t
                    }
                }
            }
        }
        return Object
    }

    boolean isStringType(Class propertyType) {
        return TO_STRING_TYPES.contains(propertyType.name)
    }

    boolean isSimpleType(Class propertyType, value) {
        MappingFactory.isSimpleType(propertyType.name) || (value instanceof Enum) || (value instanceof Map) ||
                hasDateTimeConverter(value != null ? value.getClass() : propertyType)
    }

    /**
     * Whether values of the type are dates or times that the JSON generator of the view has a converter for, such as
     * the date and time converters of JSON views, so that the generator rather than a template writes them.
     *
     * @param type a value type
     * @return whether values of the type are dates or times written by a converter
     */
    protected boolean hasDateTimeConverter(Class type) {
        groovy.json.JsonGenerator generator = getGenerator()
        generator instanceof JsonViewGenerator && ((JsonViewGenerator) generator).hasDateTimeConverter(type)
    }

    /**
     * @param key a non-null map key
     * @return the JSON object key the generator of the view writes for the map key
     */
    protected String formatMapKey(Object key) {
        groovy.json.JsonGenerator generator = getGenerator()
        generator instanceof JsonViewGenerator ? ((JsonViewGenerator) generator).formatMapKey(key) : key.toString()
    }

    protected List<Object> getJsonStackTrace(Throwable e) {
        StackTraceUtils.sanitize(e)
        e.stackTrace
                .findAll() { StackTraceElement element -> element.lineNumber > -1 }
                .collect() { StackTraceElement element ->
                    "$element.lineNumber | ${element.className}.$element.methodName".toString()
                }.toList() as List<Object>
    }

    protected List<String> getExpandProperties(JsonView jsonView, Map arguments) {
        List<String> expandProperties
        def templateEngine = jsonView.templateEngine
        def viewConfiguration = templateEngine?.viewConfiguration
        if (viewConfiguration == null || viewConfiguration.isAllowResourceExpansion()) {
            expandProperties = (List<String>) (jsonView.params.list(EXPAND) ?: ViewUtils.getStringListFromMap(EXPAND, arguments))
        } else {
            expandProperties = Collections.emptyList()
        }
        expandProperties
    }

    protected boolean includeAssociations(Map arguments) {
        ViewUtils.getBooleanFromMap(ASSOCIATIONS, arguments, true)
    }

    protected List<Link> getPaginationLinks(Object object, Long total, Parameters params) {
        long offset = params.long(PAGINATION_OFFSET, 0L)
        int max = params.int(PAGINATION_MAX, 10)
        String sort = params.get(PAGINATION_SORT)
        String order = params.get(PAGINATION_ORDER)
        getPaginationLinks(object, total, max, offset, sort, order)
    }

    protected List<Link> getPaginationLinks(Object object, Long total, Integer max, Long offset, String sort, String order) {
        Map<String, Object> linkParams = buildPaginateParams(max, offset, sort, order)
        List<Link> links = []

        if (total > 0) {
            if (total > max) {
                Map firstParams = paramsWithOffset(linkParams, 0)
                links << new Link('first', link(resource: object, method: HttpMethod.GET, absolute: true, params: firstParams))
                Long prevOffset = getPrevOffset(offset, max)
                if (prevOffset != null) {
                    Map prevParams = paramsWithOffset(linkParams, prevOffset)
                    links << new Link('prev', link(resource: object, method: HttpMethod.GET, absolute: true, params: prevParams))
                }
                Long nextOffset = getNextOffset(total, offset, max)
                if (nextOffset) {
                    Map nextParams = paramsWithOffset(linkParams, nextOffset)
                    links << new Link('next', link(resource: object, method: HttpMethod.GET, absolute: true, params: nextParams))
                }
                Long lastOffset = getLastOffset(total, max)
                if (lastOffset) {
                    Map lastParams = paramsWithOffset(linkParams, lastOffset)
                    links << new Link('last', link(resource: object, method: HttpMethod.GET, absolute: true, params: lastParams))
                }
            }
        }
        return links
    }

    protected Map<String, Object> buildPaginateParams(Integer max, Long offset, String sort, String order) {
        Map<String, Object> params = [:]
        params.put(PAGINATION_OFFSET, offset)
        params.put(PAGINATION_MAX, max)
        if (sort) {
            params.put(PAGINATION_SORT, sort)
        }
        if (order) {
            params.put(PAGINATION_ORDER, order)
        }
        return params
    }

    protected Parameters defaultPaginateParams(Map arguments) {
        TypeConvertingMap params = new TypeConvertingMap()
        params.put(PAGINATION_OFFSET, arguments.get(PAGINATION_OFFSET) ?: view.params.get(PAGINATION_OFFSET))
        params.put(PAGINATION_MAX, arguments.get(PAGINATION_MAX) ?: view.params.get(PAGINATION_MAX))
        if (arguments.containsKey(PAGINATION_SORT) || view.params.containsKey(PAGINATION_SORT)) {
            params.put(PAGINATION_SORT, arguments.get(PAGINATION_SORT) ?: view.params.get(PAGINATION_SORT))
        }
        if (arguments.containsKey(PAGINATION_ORDER) || view.params.containsKey(PAGINATION_ORDER)) {
            params.put(PAGINATION_ORDER, arguments.get(PAGINATION_ORDER) ?: view.params.get(PAGINATION_ORDER))
        }
        return new DelegatingParameters(params)
    }

    /**
     * Creates a new Parameter map with the new offset
     * Note: necessary to avoid clone until Groovy 2.5.x https://issues.apache.org/jira/browse/GROOVY-7325
     *
     * @param map The parameter map to copy
     * @param offset The new offset to use
     * @return The resulting parameters
     */
    protected Map<String, Object> paramsWithOffset(Map<String, Object> originalParameters, Long offset) {
        Map<String, Object> params = [:]
        originalParameters.each { String k, Object v ->
            params.put(k, v)
        }
        params.put(PAGINATION_OFFSET, offset)
        return params
    }

    protected Long getPrevOffset(Long offset, Integer max) {
        if (offset <= 0L) {
            return null
        }
        return Math.max(offset - max, 0L)
    }

    protected Long getNextOffset(Long total, Long offset, Integer max) {
        if (offset < 0L || offset + max >= total) {
            return null
        }
        return offset + max
    }

    protected Long getLastOffset(Long total, Integer max) {
        if (total <= 0L) {
            return null
        }
        long laststep = ((long) Math.ceil((double) total / max)) - 1L
        return Math.max(laststep * max, 0L)
    }

    groovy.json.JsonGenerator getGenerator() {
        ((JsonView) view).generator
    }

}
