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
package grails.databinding

import java.lang.annotation.Annotation
import java.lang.reflect.Array
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.security.ProtectionDomain

import groovy.transform.CompileStatic
import groovy.transform.TypeCheckingMode
import groovy.xml.slurpersupport.GPathResult
import org.codehaus.groovy.reflection.CachedMethod

import grails.databinding.converters.FormattedValueConverter
import grails.databinding.converters.ValueConverter
import grails.databinding.events.DataBindingListener
import grails.databinding.initializers.ValueInitializer
import org.grails.databinding.BigDecimalScaleCheck
import org.grails.databinding.ClosureValueConverter
import org.grails.databinding.ClosureValueInitializer
import org.grails.databinding.IndexedPropertyReferenceDescriptor
import org.grails.databinding.converters.ConversionService
import org.grails.databinding.converters.FormattedDateValueConverter
import org.grails.databinding.converters.StructuredCalendarBindingEditor
import org.grails.databinding.converters.StructuredDateBindingEditor
import org.grails.databinding.converters.StructuredSqlDateBindingEditor
import org.grails.databinding.errors.SimpleBindingError
import org.grails.databinding.xml.GPathResultMap

/**
 * A data binder that will bind nested Maps to an object.
 *
 <pre>
 class Person {
     String firstName
     Address homeAddress
 }

 class Address {
     String city
     String state
 }

 def person = new Person()
 def binder = new SimpleDataBinder()
 binder.bind person, [firstName: 'Steven', homeAddress: [city: 'St. Louis', state: 'Missouri']]
 assert person.firstName == 'Steven'
 assert person.homeAddress.city == 'St. Louis'
 assert person.homeAddress.state == 'Missouri'

 </pre>
 *
 * @author Jeff Brown
 * @author Graeme Rocher
 *
 * @since 3.0
 */
@CompileStatic
class SimpleDataBinder implements DataBinder {

    protected Map<Class, StructuredBindingEditor> structuredEditors = new HashMap<Class, StructuredBindingEditor>()
    ConversionService conversionService
    protected Map<Class, List<ValueConverter>> conversionHelpers = [:].withDefault { c -> [] }
    protected Map<Class, FormattedValueConverter> formattedValueConversionHelpers = new HashMap<Class, FormattedValueConverter>()
    protected static final List<Class> BASIC_TYPES = [
        String,
        Boolean,
        Byte,
        Short,
        Integer,
        Long,
        Float,
        Double,
        Character
    ] as List<Class>

    /**
     * The length of the longest text that is converted to a {@code BigDecimal}, a {@code BigInteger} or a
     * {@code Number}. A longer text is not converted: the property gets a binding error, as it does for a text that is
     * not a number. The same holds for a text in an array or a list, such as a repeated form field, and for each
     * comma-separated part of a text that is converted to an array.
     * <p>
     * Converting a text to a {@code BigDecimal} or a {@code BigInteger} takes time that grows with the square of its
     * length: on JDK 17 about 2.5 seconds for 400,000 digits into a {@code BigDecimal}, and 5 seconds into a
     * {@code BigInteger}. A {@code Number} gets a {@code BigDecimal} from Spring's conversion service, which takes as
     * long. A form field of that length is far below the 2 MB that Tomcat accepts for a form by default, so without
     * the limit a request with a long number in a field held the request thread for that long.
     */
    private static final int MAX_NUMBER_TEXT_LENGTH = 1000

    static final INDEXED_PROPERTY_REGEX = /(.*)\[\s*([^\s]*)\s*\]\s*$/

    /**
     * The lists, arrays and maps found to hold no {@code BigDecimal} with a scale beyond
     * {@link BigDecimalScaleCheck#MAX_SCALE} while the outermost {@link #doBind} of the thread runs. A nested object is
     * bound from a part of the value of the property that holds it, so its binding does not look into that part again.
     * {@link #convert} checks each value it converts once more, so a value changed in place while it is bound, such as
     * by a listener, is not converted either.
     */
    private static final ThreadLocal<Set<Object>> SCALE_CHECKED_CONTAINERS = new ThreadLocal<Set<Object>>()

    /** A name with more than one indexer, split after the first one: {@code columns[0]} and {@code [data]}. */
    static final MULTIPLE_INDEXERS_REGEX = /^([^\[\]]+\[[^\[\]]*\])(\[[^\[\]]*\].*)$/

    int autoGrowCollectionLimit = 256

    SimpleDataBinder() {
        registerStructuredEditor(Date, new StructuredDateBindingEditor())
        registerStructuredEditor(java.sql.Date, new StructuredSqlDateBindingEditor())
        registerStructuredEditor(Calendar, new StructuredCalendarBindingEditor())

        registerFormattedValueConverter(new FormattedDateValueConverter())
    }

    void registerStructuredEditor(Class clazz, StructuredBindingEditor editor) {
        structuredEditors[clazz] = editor
    }

    void registerConverter(ValueConverter converter) {
        conversionHelpers[converter.targetType] << converter
    }
    void registerFormattedValueConverter(FormattedValueConverter converter) {
        formattedValueConversionHelpers[converter.targetType] = converter
    }

    /**
     *
     * @param obj The object being bound to
     * @param source The data binding source
     * @see DataBindingSource
     */
    void bind(obj, DataBindingSource source) {
        bind(obj, source, null, null, null, null)
    }

    /**
     *
     * @param obj The object being bound to
     * @param source The data binding source
     * @param listener A listener which will be notified of data binding events triggered
     * by this binding
     * @see DataBindingSource
     * @see DataBindingListener
     */
    void bind(obj, DataBindingSource source, DataBindingListener listener) {
        bind(obj, source, null, null, null, listener)
    }

    /**
     *
     * @param obj The object being bound to
     * @param source The data binding source
     * @param whiteList A list of property names to be included during this
     * data binding.  All other properties represented in the binding source
     * will be ignored
     * @see DataBindingSource
     */
    void bind(obj, DataBindingSource source, List whiteList) {
        bind(obj, source, null, whiteList, null, null)
    }

    /**
     *
     * @param obj The object being bound to
     * @param source The data binding source
     * @param whiteList A list of property names to be included during this
     * data binding.  All other properties represented in the binding source
     * will be ignored
     * @param blackList A list of properties names to be excluded during
     * this data binding.
     * @see DataBindingSource
     */
    void bind(obj, DataBindingSource source, List whiteList, List blackList) {
        bind(obj, source, null, whiteList, blackList, null)
    }

    /**
     *
     * @param obj The object being bound to
     * @param gpath A GPathResult which represents the data being bound.
     * @see DataBindingSource
     */
    void bind(obj, GPathResult gpath) {
        bind(obj, new SimpleMapDataBindingSource(new GPathResultMap(gpath)))
    }

    /**
     *
     * @param obj The object being bound to
     * @param source The data binding source
     * @param filter Only properties beginning with filter will be included in the
     * data binding.  For example, if filter is &quot;person&quot; and the binding
     * source contains data for properties &quot;person.name&quot; and &quot;author.name&quot;
     * the value of &quot;person.name&quot; will be bound to obj.name.  The value of
     * &quot;author.name&quot; will be ignored.
     * @param whiteList A list of property names to be included during this
     * data binding.  All other properties represented in the binding source
     * will be ignored
     * @param blackList A list of properties names to be excluded during
     * this data binding.
     * @see DataBindingSource
     */
    void bind(obj, DataBindingSource source, String filter, List whiteList, List blackList) {
        bind(obj, source, filter, whiteList, blackList, null)
    }

    /**
     *
     * @param obj The object being bound to
     * @param source The data binding source
     * @param filter Only properties beginning with filter will be included in the
     * data binding.  For example, if filter is &quot;person&quot; and the binding
     * source contains data for properties &quot;person.name&quot; and &quot;author.name&quot;
     * the value of &quot;person.name&quot; will be bound to obj.name.  The value of
     * &quot;author.name&quot; will be ignored.
     * @param whiteList A list of property names to be included during this
     * data binding.  All other properties represented in the binding source
     * will be ignored
     * @param blackList A list of properties names to be excluded during
     * this data binding.
     * @param listener A listener which will be notified of data binding events triggered
     * by this binding
     * @see DataBindingSource
     * @see DataBindingListener
     */
    void bind(obj, DataBindingSource source, String filter, List whiteList, List blackList, DataBindingListener listener) {
        doBind(obj, source, filter, whiteList, blackList, listener, null)
    }

    protected void doBind(obj, DataBindingSource source, String filter, List whiteList, List blackList, DataBindingListener listener, errors) {
        boolean outermost = SCALE_CHECKED_CONTAINERS.get() == null
        if (outermost) {
            SCALE_CHECKED_CONTAINERS.set(Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()))
        }
        try {
            bindProperties(obj, source, filter, whiteList, blackList, listener, errors)
        } finally {
            if (outermost) {
                SCALE_CHECKED_CONTAINERS.remove()
            }
        }
    }

    private void bindProperties(obj, DataBindingSource source, String filter, List whiteList, List blackList, DataBindingListener listener, errors) {

        List<DeferredElement> deferred = new ArrayList<DeferredElement>()
        List<DeferredHeldWrite> deferredHeld = new ArrayList<DeferredHeldWrite>()
        source = groupMultipleIndexers(obj, source, filter, whiteList, blackList, deferred, deferredHeld, listener, errors)
        def keys = source.getPropertyNames()
        for (String key in keys) {
            if (!filter || key.startsWith(filter + '.')) {
                String propName = key
                if (filter) {
                    propName = key[(1 + filter.size())..-1]
                }
                def metaProperty = obj.metaClass.getMetaProperty(propName)

                if (metaProperty) { // normal property
                    if (isOkToBind(metaProperty, whiteList, blackList)) {
                        def val = source[key]
                        def scaleError = BigDecimalScaleCheck.check(val, SCALE_CHECKED_CONTAINERS.get())
                        if (scaleError != null) {
                            addBindingError(obj, propName, val, scaleError, listener, errors)
                            continue
                        }
                        try {
                            def converter = getValueConverter(obj, metaProperty.name)
                            if (converter) {
                                bindProperty(obj, source, metaProperty, converter.convert(source), listener, errors)
                            } else {
                                processProperty(obj, metaProperty, preprocessValue(val), source, listener, errors)
                            }
                        } catch (Exception e) {
                            addBindingError(obj, propName, val, e, listener, errors)
                        }
                    }
                } else {
                    def descriptor = getIndexedPropertyReferenceDescriptor(propName)
                    if (descriptor) { // indexed property
                        metaProperty = obj.metaClass.getMetaProperty(descriptor.propertyName)
                        if (metaProperty && isOkToBind(metaProperty, whiteList, blackList)) {
                            def val = source.getPropertyValue(key)
                            def scaleError = BigDecimalScaleCheck.check(val, SCALE_CHECKED_CONTAINERS.get())
                            if (scaleError != null) {
                                addBindingError(obj, propName, val, scaleError, listener, errors)
                            } else {
                                processIndexedProperty(obj, metaProperty, descriptor, val, source, listener, errors)
                            }
                        }
                    } else if (propName.startsWith('_') && propName.length() > 1) { // boolean special handling
                        def restOfPropertyName = propName[1..-1]
                        if (!source.containsProperty(restOfPropertyName)) {
                            metaProperty = obj.metaClass.getMetaProperty(restOfPropertyName)
                            if (metaProperty && isOkToBind(metaProperty, whiteList, blackList)) {
                                if ((Boolean == metaProperty.type || Boolean.TYPE == metaProperty.type)) {
                                    bindProperty(obj, source, metaProperty, false, listener, errors)
                                }
                            }
                        }
                    }
                }
            }
        }

        deferred.each { DeferredElement element ->
            // the element that the list or map holds at the index once the supplied object was bound: the supplied object
            // when it was attached, the element that was already there when it was not
            Object target = elementAt(obj, element.owner, element.element, filter)
            if (target != null) {
                SimpleMapDataBindingSource deferredSource = new SimpleMapDataBindingSource(element.entries)
                deferredSource.dataSourceAware = source.dataSourceAware
                // the entry point a nested object is bound through, so the include list and the constraints of the
                // element apply to its properties as they do when it is bound directly
                bind(target, deferredSource, listener)
            }
        }

        deferredHeld.each { DeferredHeldWrite write ->
            def held = findHeld(obj, write.owner, write.element, filter)
            String elementName = elementPath(write.element, filter)
            if (held instanceof Map) {
                writeIntoHeldMap(obj, elementName, (Map) held, write.entries, listener, errors)
            } else if (held instanceof List && writeIntoHeldList(obj, elementName, (List) held, write.entries, listener, errors)) {
                return
            } else if (!takesEntries(elementTypeOf(write.owner, obj))) {
                return
            } else {
                // the supplied value holds no element at the index: the entries are the element, as for a name with one indexer
                SimpleMapDataBindingSource elementSource = new SimpleMapDataBindingSource([(write.element): write.entries])
                elementSource.dataSourceAware = source.dataSourceAware
                bindProperties(obj, elementSource, filter, whiteList, blackList, listener, errors)
            }
        }
    }

    /**
     * Binds the first indexer of a name that has several, so {@code columns[0][data]} sets the
     * {@code data} entry of the element at {@code columns[0]}, the same as {@code columns[0].data}
     * does. The entries of one element are gathered into a map under {@code columns[0]}. When that element
     * is a map that the object already holds, the entries are written into it, and when the source supplies
     * the element as an object that is not a map, the entries are put in {@code deferred}, to be bound as its properties.
     *
     * @return the source itself when no name has more than one indexer, else a copy where those names are grouped
     */
    private DataBindingSource groupMultipleIndexers(obj, DataBindingSource source, String filter, List whiteList, List blackList, List<DeferredElement> deferred, List<DeferredHeldWrite> deferredHeld, DataBindingListener listener, errors) {
        Set<String> names = source.getPropertyNames()
        String prefix = filter ? filter + '.' : ''
        // the indexers are counted in the name that is left once the filter is taken off, a filter such as
        // selected[0] has an indexer of its own
        if (!names.any { String name -> name.startsWith(prefix) && name.substring(prefix.size()) =~ MULTIPLE_INDEXERS_REGEX }) {
            return source
        }
        Map<String, Object> grouped = new LinkedHashMap<String, Object>()
        Map<String, Map<String, Object>> elements = new LinkedHashMap<String, Map<String, Object>>()
        for (String name in names) {
            def matcher = name.startsWith(prefix) ? (name.substring(prefix.size()) =~ MULTIPLE_INDEXERS_REGEX) : null
            def rest = matcher ? (matcher.group(2) =~ /^\[\s*([^\s\]]*)\s*\](.*)$/) : null
            if (rest != null && rest.matches()) {
                String key = rest.group(1)
                if (key.size() > 2 && ((key.startsWith("'") && key.endsWith("'")) || (key.startsWith('"') && key.endsWith('"')))) {
                    key = key[1..-2]
                }
                String elementKey = prefix + unquotedLastIndex(matcher.group(1))
                def target = indexedTarget(obj, elementKey, filter)
                if (target != null) {
                    // a list names its elements by position, so 1 and 01 are one element; a map by the text of the key
                    Integer position = positionOf(target.index)
                    if (position == null) {
                        addBindingError(obj, name.substring(prefix.size()), source.getPropertyValue(name),
                                new IllegalArgumentException('The index [' + (target.index.size() > 40 ? target.index.take(40) + '...' : target.index) +
                                        '] is not a position in a list, which is a number that an int holds'), listener, errors)
                        continue
                    }
                    elementKey = prefix + target.propertyName + '[' + position + ']'
                }
                elements.computeIfAbsent(elementKey) { new LinkedHashMap<String, Object>() }.put(key + rest.group(2), source.getPropertyValue(name))
            } else {
                grouped.put(name, source.getPropertyValue(name))
            }
        }
        elements.each { String element, Map<String, Object> entries ->
            def supplied = grouped.get(element)
            MetaProperty owner = indexedOwner(obj, element, filter)
            boolean okToBind = owner != null && isOkToBind(owner, whiteList, blackList)
            if (supplied != null && !(supplied instanceof Map)) {
                // only an element that the bind accepts, of a property the object has, in a list or map that takes the index, is bound at all
                if (okToBind && indexAccepted(obj, owner, element, filter)) {
                    deferred.add(new DeferredElement(owner, element, entries))
                }
                return
            }
            if (supplied instanceof Map) {
                entries.putAll((Map) supplied)
            }
            if (okToBind && grouped.containsKey(prefix + owner.name)) {
                // the whole value of the property is supplied too: it is bound first, and these entries are written into the element
                // that the property holds then, not into the element it held before, which the supplied value replaces
                // the element the property holds then is the one the request supplied, so the request gets a copy of that element to
                // bind, and its own value is not written into
                String wholeKey = prefix + owner.name
                grouped.put(wholeKey, withCopiedElement(grouped.get(wholeKey), getIndexedPropertyReferenceDescriptor(elementPath(element, filter))?.index))
                grouped.remove(element)
                deferredHeld.add(new DeferredHeldWrite(owner, element, entries))
                return
            }
            def held = okToBind ? findHeld(obj, owner, element, filter) : null
            String elementName = elementPath(element, filter)
            if (held instanceof Map) {
                writeIntoHeldMap(obj, elementName, (Map) held, entries, listener, errors)
                grouped.remove(element)
            } else if (held instanceof List && writeIntoHeldList(obj, elementName, (List) held, entries, listener, errors)) {
                grouped.remove(element)
            } else if (owner != null && okToBind && !takesEntries(elementTypeOf(owner, obj))) {
                // an element that the binder cannot build from the entries is left out, as the name was before several indexers were
                // grouped, so that the other fields still bind
                return
            } else {
                grouped.put(element, entries)
            }
        }
        SimpleMapDataBindingSource result = new SimpleMapDataBindingSource(grouped)
        result.dataSourceAware = source.dataSourceAware
        result
    }

    /**
     * The element name with the last index written without the quotes around it, so that {@code cols['a'][x]} and {@code cols[a][y]},
     * two spellings of the same map index, are entries of one element. Only a key of word characters, {@code -} and {@code $} is
     * unquoted: any other key is read from the text as it is written.
     */
    private static String unquotedLastIndex(String element) {
        def quoted = element =~ /^(.*)\[(['"])([A-Za-z0-9_$\-]+)\2\]$/
        quoted.matches() ? quoted.group(1) + '[' + quoted.group(3) + ']' : element
    }

    /**
     * The type of the elements that the list or map property holds, from its generic declaration, or null when it has none.
     */
    private Class elementTypeOf(MetaProperty owner, obj) {
        def field = getField(obj.getClass(), owner.name)
        def genericType = field?.genericType
        if (!(genericType instanceof ParameterizedType)) {
            return null
        }
        def arguments = ((ParameterizedType) genericType).actualTypeArguments
        def argument = Map.isAssignableFrom(owner.type) ? (arguments.length > 1 ? arguments[1] : null) : arguments[0]
        argument instanceof Class ? (Class) argument : argument instanceof ParameterizedType ? (Class) ((ParameterizedType) argument).rawType : null
    }

    /**
     * Whether an element of the type can be built from the entries of one index: an element with no declared type, or of a type
     * that a map is, such as {@code Map} or {@code Object}, takes the map, and a class of the application with a constructor of no
     * arguments is bound property by property. Another type, such as {@code String} or {@code List}, cannot be built from them.
     */
    private static boolean takesEntries(Class elementType) {
        if (elementType == null || elementType.isAssignableFrom(LinkedHashMap)) {
            return true
        }
        !elementType.isInterface() && !elementType.isPrimitive() && !elementType.isArray() && !elementType.isEnum() &&
                !Modifier.isAbstract(elementType.modifiers) && !elementType.name.startsWith('java.') &&
                elementType.constructors.any { it.parameterCount == 0 }
    }

    private static String elementPath(String element, String filter) {
        if (filter) {
            return element.startsWith(filter + '.') ? element[(1 + filter.size())..-1] : element
        }
        element
    }

    /**
     * The property that owns the element named by {@code element}, {@code columns} for {@code columns[0]}, or null
     * when the name is outside the filter, is no indexed name, or the object has no such property.
     */
    private MetaProperty indexedOwner(obj, String element, String filter) {
        if (filter && !element.startsWith(filter + '.')) {
            return null
        }
        def descriptor = getIndexedPropertyReferenceDescriptor(elementPath(element, filter))
        descriptor ? obj.metaClass.getMetaProperty(descriptor.propertyName) : null
    }

    /**
     * Whether the list or map that the object holds in the property takes the element's index: a position inside the list or
     * below the growth limit, a key the map has or a map below the growth limit. Any other kind of property takes it.
     */
    private boolean indexAccepted(obj, MetaProperty owner, String element, String filter) {
        def descriptor = getIndexedPropertyReferenceDescriptor(elementPath(element, filter))
        def held
        try {
            held = owner.getProperty(obj)
        } catch (Exception ignored) {
            held = null
        }
        String index = descriptor.index
        if (held instanceof Map || (held == null && Map.isAssignableFrom(owner.type))) {
            return held == null || ((Map) held).containsKey(index) || ((Map) held).size() < autoGrowCollectionLimit
        }
        if ((held instanceof List || (held == null && List.isAssignableFrom(owner.type))) && index ==~ /\d+/) {
            Integer position = positionOf(index)
            return position != null && (position < autoGrowCollectionLimit || (held != null && position < ((List) held).size()))
        }
        true
    }

    /**
     * The property and the index of an element whose property is a list, a set or an array, which are named by position, or
     * null for any other element, a map among them, whose elements are named by the text of the key.
     */
    private Map<String, String> indexedTarget(obj, String element, String filter) {
        def descriptor = getIndexedPropertyReferenceDescriptor(elementPath(element, filter))
        MetaProperty owner = descriptor ? obj.metaClass.getMetaProperty(descriptor.propertyName) : null
        if (owner != null && (Collection.isAssignableFrom(owner.type) || owner.type.isArray())) {
            return [propertyName: descriptor.propertyName, index: descriptor.index]
        }
        null
    }

    /**
     * The position that the text names in a list, or null when it is not made of digits or names more than an int holds. The text
     * is not converted to a number, so a text of any length is read the same way: the zeros in front are dropped, and more than
     * ten digits are more than an int has.
     */
    private static Integer positionOf(String index) {
        if (index == null || !(index ==~ /\d+/)) {
            return null
        }
        String digits = index.replaceFirst(/^0+(?=\d)/, '')
        if (digits.length() > 10) {
            return null
        }
        long value = Long.parseLong(digits)
        value > Integer.MAX_VALUE ? null : (int) value
    }

    /**
     * The map or list that the object already holds at the element, or null.
     */
    private Object findHeld(obj, MetaProperty metaProperty, String element, String filter) {
        def descriptor = getIndexedPropertyReferenceDescriptor(elementPath(element, filter))
        def held
        try {
            held = metaProperty.getProperty(obj)
        } catch (Exception ignored) {
            return null
        }
        def index = descriptor.index
        def selected = null
        if (held instanceof Map) {
            Object key = keyOf((Map) held, index)
            selected = key == null ? null : ((Map) held).get(key)
        } else if (held instanceof List && positionOf(index) != null && positionOf(index) < ((List) held).size()) {
            selected = ((List) held).get(positionOf(index))
        }
        (selected instanceof Map || selected instanceof List) ? selected : null
    }

    /**
     * Writes the entries whose keys are all positions into a list that the object holds, {@code rows[0][1]} for
     * {@code rows} holding a list of lists, and leaves the list as it is, returning false, when a key is anything else.
     * Each write asks the listener first, as the bind of a property does: the list is the target and the position is the
     * property name, and a listener that returns false from {@code beforeBinding} leaves that position as it was.
     */
    private boolean writeIntoHeldList(obj, String elementName, List held, Map<String, Object> entries, DataBindingListener listener, errors) {
        if (!entries.keySet().every { String key -> key ==~ /\d+/ }) {
            return false
        }
        entries.each { String key, Object value ->
            if (rejectedScale(obj, elementName + '[' + key + ']', value, listener, errors)) {
                return
            }
            Integer position = positionOf(key)
            if (position == null) {
                addBindingError(obj, elementName + '[' + key.take(40) + (key.size() > 40 ? '...' : '') + ']', value,
                        new IllegalArgumentException('The index is not a position in a list, which is a number that an int holds'), listener, errors)
                return
            }
            // the list grows only as far as it does for an index of its own: below the growth limit, or inside the list
            if (position < autoGrowCollectionLimit || position < held.size()) {
                Boolean asked = askedToBind(obj, elementName + '[' + key + ']', held, key, value, listener, errors)
                if (asked) {
                    // a list that refuses the write, such as an unmodifiable one, is reported as a binding error of the name
                    // that was supplied and is left as it was, so that the other entries and fields still bind
                    int sizeBefore = held.size()
                    try {
                        while (held.size() <= position) {
                            held.add(null)
                        }
                        held.set(position, value)
                    } catch (Exception e) {
                        // a list that took the positions it grew by but refused the value is cut back to its size
                        try {
                            while (held.size() > sizeBefore) {
                                held.remove(held.size() - 1)
                            }
                        } catch (Exception ignored) {
                            // a list that cannot be cut back is reported below with the refused write
                        }
                        addBindingError(obj, elementName + '[' + key + ']', value, e, listener, errors)
                    }
                }
                if (asked != null) {
                    listener?.afterBinding(held, key, errors)
                }
            }
        }
        true
    }

    /**
     * Asks the listener whether a write into a held map or list may go ahead, as the bind of a property does. A listener that
     * throws is a binding error of the name that was supplied and the write is left out, so that the other entries and fields still bind.
     *
     * @return true to write, false when the listener refuses, and null when it threw: {@code afterBinding} is not called then, as for a property
     */
    private Boolean askedToBind(obj, String name, Object held, String key, Object value, DataBindingListener listener, errors) {
        if (listener == null) {
            return true
        }
        try {
            return listener.beforeBinding(held, key, value, errors) != false
        } catch (Exception e) {
            addBindingError(obj, name, value, e, listener, errors)
            return null
        }
    }

    /**
     * Writes the entries into a map that the object already holds. A key the map does not have is added while the map is
     * below the growth limit, as for a map entry of its own. Each write asks the listener first, as the bind of a property does:
     * the map is the target and the key is the property name, and a listener that returns false from {@code beforeBinding}
     * leaves that key as it was; {@code afterBinding} is called for each key that the map takes, written or not.
     */
    private void writeIntoHeldMap(obj, String elementName, Map held, Map<String, Object> entries, DataBindingListener listener, errors) {
        entries.each { String key, Object value ->
            if (rejectedScale(obj, elementName + '[' + key + ']', value, listener, errors)) {
                return
            }
            if (held.containsKey(key) || held.size() < autoGrowCollectionLimit) {
                Boolean asked = askedToBind(obj, elementName + '[' + key + ']', held, key, value, listener, errors)
                if (asked) {
                    // a map that refuses the write, such as an unmodifiable one, is reported as a binding error of the name that
                    // was supplied and is left as it was, so that the other keys and fields still bind
                    try {
                        held.put(key, value)
                    } catch (Exception e) {
                        addBindingError(obj, elementName + '[' + key + ']', value, e, listener, errors)
                    }
                }
                if (asked != null) {
                    listener?.afterBinding(held, key, errors)
                }
            }
        }
    }

    /**
     * A copy of the whole value a request supplied for a list or map property, in which the element at the index is a copy too, so
     * that entries written into that element do not reach the request. A copy of a sorted map is a sorted map with the same comparator, and a copy of the element keeps its type where it can be
     * cloned, and is a {@code LinkedHashMap} or an {@code ArrayList} otherwise. An array is taken as a list, and the key of a map is matched by its text, as the index is. Any other whole value is returned as it is.
     */
    private Object withCopiedElement(Object whole, Object index) {
        if (index == null) {
            return whole
        }
        if (whole instanceof Object[]) {
            whole = new ArrayList(Arrays.asList((Object[]) whole))
        }
        if (whole instanceof List) {
            List copy = new ArrayList((List) whole)
            Integer position = positionOf(index.toString())
            if (position != null && position < copy.size()) {
                copy.set(position, copyElement(copy.get(position)))
            }
            return copy
        }
        if (whole instanceof Map) {
            String indexText = index.toString()
            Object key = keyOf((Map) whole, indexText)
            Map copy
            if (whole instanceof SortedMap && (key != null || takesText((Map) whole, indexText))) {
                // a sorted map keeps its type and comparator, as the property may be declared as one, when the text can be a key of it
                copy = new TreeMap((Comparator) ((SortedMap) whole).comparator())
                copy.putAll((Map) whole)
            } else {
                copy = new LinkedHashMap((Map) whole)
            }
            if (key != null) {
                copy.put(key, copyElement(copy.get(key)))
            }
            return copy
        }
        whole
    }

    /**
     * The key of the map that the index of a name stands for: the index itself where the map has it, as its own lookup finds it, and
     * otherwise the key whose text is the index, so that a map with number keys is indexed as the name gives the index. A sorted map
     * that cannot compare the text to its keys has none of the first kind.
     */
    private static Object keyOf(Map map, String index) {
        try {
            if (map.containsKey(index)) {
                return index
            }
        } catch (RuntimeException ignored) {
            // a sorted map whose comparator does not take the text, whatever it throws: the keys are searched by their text below
        }
        map.keySet().find { it != null && it.toString() == index }
    }

    private static boolean takesText(Map map, String index) {
        try {
            map.containsKey(index)
            return true
        } catch (RuntimeException ignored) {
            // a sorted map whose comparator does not take the text
            return false
        }
    }

    private static Object copyElement(Object element) {
        if (!(element instanceof Map || element instanceof List)) {
            return element
        }
        if (element instanceof Cloneable) {
            try {
                Object cloned = element.getClass().getMethod('clone').invoke(element)
                if (cloned != null && !cloned.is(element)) {
                    return cloned
                }
            } catch (Exception ignored) {
                // a type without a public clone, or one whose clone is the element itself, is copied as a LinkedHashMap or an ArrayList
            }
        }
        element instanceof Map ? new LinkedHashMap((Map) element) : new ArrayList((List) element)
    }

    /**
     * Whether the value holds a BigDecimal beyond the permitted scale, which is then reported as a binding error, as the
     * bind of a name with one indexer does, and is not written.
     */
    private boolean rejectedScale(obj, String name, Object value, DataBindingListener listener, errors) {
        NumberFormatException scaleError = BigDecimalScaleCheck.check(value, SCALE_CHECKED_CONTAINERS.get())
        if (scaleError != null) {
            addBindingError(obj, name, value, scaleError, listener, errors)
            return true
        }
        false
    }

    /**
     * The element that the list or map the property holds has at the index of the element name, or null.
     */
    private Object elementAt(obj, MetaProperty owner, String element, String filter) {
        def descriptor = getIndexedPropertyReferenceDescriptor(elementPath(element, filter))
        def held
        try {
            held = owner.getProperty(obj)
        } catch (Exception ignored) {
            return null
        }
        String index = descriptor.index
        if (held instanceof Map) {
            return ((Map) held).get(index)
        }
        if (held instanceof List && positionOf(index) != null && positionOf(index) < ((List) held).size()) {
            return ((List) held).get(positionOf(index))
        }
        null
    }

    /**
     * The entries of a name with several indexers whose element was supplied as an object, bound to the element the
     * list or map holds once the supplied object has been bound.
     */
    private static class DeferredElement {
        final MetaProperty owner
        final String element
        final Map<String, Object> entries

        DeferredElement(MetaProperty owner, String element, Map<String, Object> entries) {
            this.owner = owner
            this.element = element
            this.entries = entries
        }
    }

    /**
     * The entries of a name with several indexers whose property was supplied as a whole value too, written into the element that
     * the property holds once that value has been bound.
     */
    private static class DeferredHeldWrite {
        final MetaProperty owner
        final String element
        final Map<String, Object> entries

        DeferredHeldWrite(MetaProperty owner, String element, Map<String, Object> entries) {
            this.owner = owner
            this.element = element
            this.entries = entries
        }
    }

    protected boolean isOkToBind(String propName, List whiteList, List blackList) {
        'class' != propName && 'classLoader' != propName && 'protectionDomain' != propName && 'metaClass' != propName && 'metaPropertyValues' != propName && 'properties' != propName && !blackList?.contains(propName) && (!whiteList || whiteList.contains(propName) || whiteList.find { it -> it?.toString()?.startsWith(propName + '.') })
    }

    protected boolean isOkToBind(MetaProperty property, List whitelist, List blacklist) {
        isOkToBind(property.name, whitelist, blacklist) &&
                (property.type != null) &&
                !Modifier.isStatic(property.modifiers) &&
                !(ClassLoader.isAssignableFrom(property.type) || ProtectionDomain.isAssignableFrom(property.type) || MetaProperty.isAssignableFrom(property.type) || CachedMethod.isAssignableFrom(property.type))
    }

    protected IndexedPropertyReferenceDescriptor getIndexedPropertyReferenceDescriptor(propName) {
        IndexedPropertyReferenceDescriptor descriptor
        def matcher = propName =~ INDEXED_PROPERTY_REGEX
        if (matcher) {
            def indexedPropertyName = matcher.group(1)
            def index = matcher.group(2)
            if (index.size() > 2 && ((index.startsWith("'") && index.endsWith("'")) || (index.startsWith('"') && index.endsWith('"')))) {
                index = index[1..-2]
            }
            descriptor = new IndexedPropertyReferenceDescriptor(propertyName: indexedPropertyName, index: index)
        }
        descriptor
    }

    protected processProperty(obj, MetaProperty metaProperty, val, DataBindingSource source, DataBindingListener listener, errors) {
        def propName = metaProperty.name
        def propertyType = metaProperty.type
        if (structuredEditors.containsKey(propertyType) && ('struct' == val || 'date.struct' == val)) {
            def structuredEditor = structuredEditors[propertyType]
            val = structuredEditor.getPropertyValue(obj, propName, source)
        }
        bindProperty(obj, source, metaProperty, val, listener, errors)
    }

    protected SimpleMapDataBindingSource splitIndexedStruct(IndexedPropertyReferenceDescriptor indexedPropertyReferenceDescriptor, DataBindingSource source) {
        def propName = indexedPropertyReferenceDescriptor.propertyName
        Map structValues = new HashMap()
        String prefix = indexedPropertyReferenceDescriptor.toString()
        for (String propertyName: source.propertyNames) {
            if (propertyName.startsWith(prefix)) {
                String deIndexedPropertyName = propName
                String[] parts = propertyName.split('_')
                if (parts.length > 1) {
                    deIndexedPropertyName = deIndexedPropertyName + '_' + parts[1]
                }
                structValues.put(deIndexedPropertyName, source.getPropertyValue(propertyName))
            }
        }
        new SimpleMapDataBindingSource(structValues)
    }

    protected processIndexedProperty(obj, MetaProperty metaProperty, IndexedPropertyReferenceDescriptor indexedPropertyReferenceDescriptor,
        val, DataBindingSource source, DataBindingListener listener, errors) {

        def propName = indexedPropertyReferenceDescriptor.propertyName
        def propertyType = metaProperty.type
        Class genericType = getReferencedTypeForCollection(propName, obj)

        if (structuredEditors.containsKey(genericType) && ('struct' == val || 'date.struct' == val)) {
            def structuredEditor = structuredEditors[genericType]
            val = structuredEditor.getPropertyValue(obj, propName, splitIndexedStruct(indexedPropertyReferenceDescriptor, source))
        }

        if (propertyType.isArray()) {
            def index = Integer.parseInt(indexedPropertyReferenceDescriptor.index)
            def array = initializeArray(obj, propName, propertyType.componentType, index)
            if (array != null) {
                addElementToArrayAt(array, index, val)
            }
        } else if (Collection.isAssignableFrom(propertyType)) {
            def index = Integer.parseInt(indexedPropertyReferenceDescriptor.index)
            Collection collectionInstance = initializeCollection(obj, propName, propertyType)
            def indexedInstance = null
            if (!(Set.isAssignableFrom(propertyType))) {
                indexedInstance = collectionInstance[index]
            }
            if (indexedInstance == null) {
                if (genericType) {
                    if (genericType.isAssignableFrom(val?.getClass())) {
                        addElementToCollectionAt(obj, propName, collectionInstance, index, val)
                    } else if (isBasicType(genericType)) {
                        addElementToCollectionAt(obj, propName, collectionInstance, index, convert(genericType, val))
                    } else if (val instanceof Map) {
                        indexedInstance = genericType.getDeclaredConstructor().newInstance()
                        bind(indexedInstance, new SimpleMapDataBindingSource(val), listener)
                        addElementToCollectionAt(obj, propName, collectionInstance, index, indexedInstance)
                    } else if (val instanceof DataBindingSource) {
                        indexedInstance = genericType.getDeclaredConstructor().newInstance()
                        bind(indexedInstance, val, listener)
                        addElementToCollectionAt(obj, propName, collectionInstance, index, indexedInstance)
                    } else if (genericType.isEnum() && val instanceof CharSequence) {
                        def enumValue = convertStringToEnum(genericType, val.toString())
                        addElementToCollectionAt(obj, propName, collectionInstance, index, enumValue)
                    } else {
                        addElementToCollectionAt(obj, propName, collectionInstance, index, convert(genericType, val))
                    }
                } else {
                    addElementToCollectionAt(obj, propName, collectionInstance, index, val)
                }
            } else {
                if (val instanceof Map) {
                    bind(indexedInstance, new SimpleMapDataBindingSource(val), listener)
                } else if (val instanceof DataBindingSource) {
                    bind(indexedInstance, val, listener)
                } else if (val == null && indexedInstance != null) {
                    addElementToCollectionAt(obj, propName, collectionInstance, index, null)
                }
            }
        } else if (Map.isAssignableFrom(propertyType)) {
            Map mapInstance = initializeMap(obj, propName)
            if (mapInstance.size() < autoGrowCollectionLimit || mapInstance.containsKey(indexedPropertyReferenceDescriptor.index)) {
                def referencedType = getReferencedTypeForCollection(propName, obj)
                if (referencedType != null) {
                    if (val instanceof Map) {
                        mapInstance[indexedPropertyReferenceDescriptor.index] = referencedType.isInstance(val) ? val : referencedType.newInstance(val)
                    } else {
                        mapInstance[indexedPropertyReferenceDescriptor.index] = convert(referencedType, val)
                    }
                } else {
                    mapInstance[indexedPropertyReferenceDescriptor.index] = val
                }
            }
        }
    }

    @CompileStatic(TypeCheckingMode.SKIP)
    protected initializeArray(obj, String propertyName, Class arrayType, int index) {
        Object[] array = obj[propertyName]
        if (array == null && index < autoGrowCollectionLimit) {
            array = Array.newInstance(arrayType, index + 1)
            obj[propertyName] = array
        } else if (array != null && array.length <= index && index < autoGrowCollectionLimit) {
            def newArray = Array.newInstance(arrayType, index + 1)
            System.arraycopy(array, 0, newArray, 0, array.length)
            array = newArray
            obj[propertyName] = newArray
        }
        array
    }

    protected boolean isBasicType(Class c) {
        BASIC_TYPES.contains(c) || c.isPrimitive()
    }

    protected Class<?> getReferencedTypeForCollectionInClass(String propertyName, Class clazz) {
        Class referencedType
        def field = getField(clazz, propertyName)
        if (field) {
            def genericType = field.genericType
            if (genericType instanceof ParameterizedType) {
                ParameterizedType pt = (ParameterizedType) genericType
                Class rawType = pt.getRawType()
                if (Map.isAssignableFrom(rawType)) {
                    referencedType = pt.getActualTypeArguments()[1]
                } else {
                    referencedType = pt.getActualTypeArguments()[0]
                }
            }
        }
        referencedType
    }

    protected Class<?> getReferencedTypeForCollection(String propertyName, Object obj) {
        getReferencedTypeForCollectionInClass(propertyName, obj.getClass())
    }

    protected boolean isOkToAddElementAt(Collection collection, int index) {
        boolean isOk
        if (collection instanceof Set) {
            isOk = collection.size() < autoGrowCollectionLimit
        } else {
            isOk = (index < autoGrowCollectionLimit || index < collection.size())
        }
        return isOk
    }

    @CompileStatic(TypeCheckingMode.SKIP)
    protected addElementToCollectionAt(obj, String propertyName, Collection collection, index, val) {
        if (isOkToAddElementAt(collection, index)) {
            if (collection instanceof Set) {
                collection.add(val)
            } else {
                collection[index] = val
            }
        }
    }

    @CompileStatic(TypeCheckingMode.SKIP)
    protected addElementToArrayAt(array, index, val) {
        if (array.length > index) {
            array[index] = convert(array.class.componentType, val)
        }
    }

    protected Map initializeMap(obj, String propertyName) {
        if (obj[propertyName] == null) {
            obj[propertyName] = [:]
        }
        return (Map) obj[propertyName]
    }

    protected Collection initializeCollection(obj, String propertyName, Class type, boolean reuseExistingCollectionIfExists = true) {
        def val = null
        if (reuseExistingCollectionIfExists) {
            val = obj[propertyName]
        }
        if (val == null) {
            val = getDefaultCollectionInstanceForType(type)
            obj[propertyName] = val
        }
        return (Collection) val
    }

    protected getDefaultCollectionInstanceForType(Class type) {
        def val
        if (List.isAssignableFrom(type)) {
            val = []
        } else if (SortedSet.isAssignableFrom(type)) {
            val = new TreeSet()
        } else if (LinkedHashSet.isAssignableFrom(type)) {
            val = new LinkedHashSet()
        } else if (Collection.isAssignableFrom(type)) {
            val = new HashSet()
        }
        val
    }

    /**
     * Get a ValueConverter for field
     *
     * @param field The field to retrieve a converter for
     * @param formattingValue The format that the converter will use
     * @return a ValueConverter for field which uses formattingValue for its format
     * @see BindingFormat
     */
    protected ValueConverter getFormattedConverter(Field field, String formattingValue) {
        ValueConverter converter
        def formattedConverter = formattedValueConversionHelpers[field.type]
        if (formattedConverter) {
            converter = { SimpleMapDataBindingSource source ->
                def value = preprocessValue(source.getPropertyValue(field.name))
                def convertedValue = null
                if (value != null) {
                    convertedValue = formattedConverter.convert(value, formattingValue)
                }
                convertedValue
            } as ValueConverter
        }
        converter
    }

    protected Field getField(Class clazz, String fieldName) {
        Field field = null
        try {
            field = clazz.getDeclaredField(fieldName)
        } catch (NoSuchFieldException ignored) {
            def superClass = clazz.getSuperclass()
            if (superClass != Object) {
                field = getField(superClass, fieldName)
            }
        }
        return field
    }

    protected ValueConverter getValueConverterForField(obj, String propName) {
        ValueConverter converter
        try {
            def field = getField(obj.getClass(), propName)
            if (field) {
                def annotation = field.getAnnotation(BindUsing)
                if (annotation) {
                    def valueClass = getValueOfBindUsing(annotation)
                    if (Closure.isAssignableFrom(valueClass)) {
                        Closure closure = (Closure) valueClass.newInstance(null, null)
                        converter = new ClosureValueConverter(converterClosure: closure.curry(obj), targetType: field.type)
                    }
                } else {
                    annotation = field.getAnnotation(BindingFormat)
                    if (annotation) {
                        converter = getFormattedConverter(field, getFormatString(annotation))
                    }
                }
            }
            return converter
        } catch (Exception ignored) {
        }
    }

    /**
     * @param annotation An instance of grails.databinding.BindingUsing or org.grails.databinding.BindingUsing
     * @return the value Class of the annotation
     */
    protected Class getValueOfBindUsing(Annotation annotation) {
        assert annotation instanceof BindUsing
        if (annotation instanceof BindUsing) {
            return ((BindUsing) annotation).value()
        }
    }

    /**
     * @param annotation An instance of grails.databinding.BindingFormat or org.grails.databinding.BindingFormat
     * @return the value String of the annotation
     */
    protected String getFormatString(Annotation annotation) {
        assert annotation instanceof BindingFormat
        if (annotation instanceof BindingFormat) {
            return ((BindingFormat) annotation).value()
        }
    }

    protected ValueConverter getValueConverterForClass(obj, String propName) {
        ValueConverter converter
        def objClass = obj.getClass()
        def annotation = objClass.getAnnotation(BindUsing)
        if (annotation) {
            def valueClass = getValueOfBindUsing(annotation)
            if (BindingHelper.isAssignableFrom(valueClass)) {
                BindingHelper dataConverter = (BindingHelper) valueClass.getDeclaredConstructor().newInstance()
                converter = new ClosureValueConverter(converterClosure: { DataBindingSource it -> dataConverter.getPropertyValue(obj, propName, it) })
            }
        }
        converter
    }

    protected ValueConverter getValueConverter(obj, String propName) {
        def converter = getValueConverterForField(obj, propName)
        if (!converter) {
            converter = getValueConverterForClass(obj, propName)
        }
        converter
    }

    @CompileStatic(TypeCheckingMode.SKIP)
    protected convertStringToEnum(Class<? extends Enum> enumClass, String value) {
        try {
            enumClass.valueOf(value)
        } catch (IllegalArgumentException iae) {}
    }

    protected preprocessValue(propertyValue) {
        propertyValue
    }

    protected setPropertyValue(obj, DataBindingSource source, MetaProperty metaProperty, propertyValue, DataBindingListener listener) {
        def convertCollectionElements = false
        if (propertyValue instanceof Collection) {
            def referencedType = getReferencedTypeForCollection(metaProperty.name, obj)
            if (referencedType) {
                def nonAssignableValue = propertyValue.find { it != null && !(referencedType.isAssignableFrom(it.getClass())) }
                if (nonAssignableValue != null) {
                    convertCollectionElements = true
                }
            }
        }

        setPropertyValue(obj, source, metaProperty, propertyValue, listener, convertCollectionElements)
    }

    protected setPropertyValue(obj, DataBindingSource source, MetaProperty metaProperty, propertyValue, DataBindingListener listener, boolean convertCollectionElements) {
        def propName = metaProperty.name
        def propertyType
        def propertyGetter
        if (metaProperty instanceof MetaBeanProperty) {
            def mbp = (MetaBeanProperty) metaProperty
            propertyType = mbp.getter?.returnType ?: mbp.field?.type
            if (propertyType && (propertyType.interface || Modifier.isAbstract(propertyType.modifiers))) {
                propertyType = mbp.field?.type
            }
            propertyGetter = mbp.getter
        }
        if (propertyType == null || propertyType == Object) {
            propertyType = metaProperty.type
            if (propertyType == null || propertyType == Object) {
                propertyType = getField(obj.getClass(), propName)?.type ?: Object
            }
        }
        if (propertyValue == null || propertyType == Object || propertyType.isAssignableFrom(propertyValue.getClass())) {
            if (convertCollectionElements && ((!(propertyValue instanceof Range) && propertyValue instanceof Collection && Collection.isAssignableFrom(propertyType) && propertyGetter))) {
                addElementsToCollection(obj, propName, propertyValue, true)
            } else {
                obj[propName] = propertyValue
            }
        } else if (propertyValue instanceof List &&
                  Set.isAssignableFrom(propertyType) &&
                  !SortedSet.isAssignableFrom(propertyType)) {
            addElementsToCollection(obj, propName, propertyValue, true)
        } else {
            if (propertyValue instanceof Map) {
                if (Collection.isAssignableFrom(propertyType) &&
                   propertyValue.size() == 1 &&
                   ((Map) propertyValue)[propertyValue.keySet()[0]] instanceof List) {
                    def key = propertyValue.keySet()[0]
                    List list = (List) ((Map)propertyValue)[key]
                    addElementsToCollection(obj, propName, list)
                } else {
                    if (obj[propName] == null) {
                        initializeProperty(obj, propName, propertyType, source)
                    }
                    bind(obj[propName], new SimpleMapDataBindingSource(propertyValue), listener)
                }
            } else if (propertyValue instanceof DataBindingSource) {
                if (Collection.isAssignableFrom(propertyType) &&
                   propertyValue.size() == 1 &&
                   ((Map) propertyValue)[propertyValue.getPropertyNames()[0]] instanceof List) {
                    def key = propertyValue.getPropertyNames()[0]
                    List list = (List) ((Map)propertyValue)[key]
                    addElementsToCollection(obj, propName, list)
                } else {
                    if (obj[propName] == null) {
                        initializeProperty(obj, propName, propertyType, source)
                    }
                    bind(obj[propName], propertyValue, listener)
                }
            } else if (Collection.isAssignableFrom(propertyType) && propertyValue instanceof String) {
                addElementToCollection(obj, propName, propertyType, propertyValue, true)
            } else if (Collection.isAssignableFrom(propertyType) && propertyValue instanceof Number) {
                addElementToCollection(obj, propName, propertyType, propertyValue, true)
            } else if (Collection.isAssignableFrom(propertyType) && propertyValue.getClass().isArray()) {
                addElementsToCollection(obj, propName, propertyValue as Collection, true)
            } else {
                obj[propName] = convert(propertyType, propertyValue)
            }
        }
    }
    protected addElementToCollection(obj, String propName, Class propertyType, propertyValue, boolean clearCollection) {
        boolean isSet = false
        def coll = initializeCollection(obj, propName, propertyType)
        if (coll != null) {
            if (clearCollection) {
                coll.clear()
            }
            def referencedType = getReferencedTypeForCollection(propName, obj)
            if (referencedType != null) {
                if (propertyValue == null || referencedType.isAssignableFrom(propertyValue.getClass())) {
                    coll << propertyValue
                    isSet = true
                } else {
                    coll << convert(referencedType, propertyValue)
                    isSet = true
                }
            }
        }
        isSet
    }

    protected bindProperty(obj, DataBindingSource source, MetaProperty metaProperty, propertyValue, DataBindingListener listener, errors) {
        def propName = metaProperty.name
        if (listener == null || listener.beforeBinding(obj, propName, propertyValue, errors) != false) {
            try {
                setPropertyValue(obj, source, metaProperty, propertyValue, listener)
            } catch (Exception e) {
                addBindingError(obj, propName, propertyValue, e, listener, errors)
            }
        } else if (listener != null && propertyValue instanceof Map && obj[propName] != null) {
            bind(obj[propName], new SimpleMapDataBindingSource(propertyValue))
        }
        listener?.afterBinding(obj, propName, errors)
    }

    protected addBindingError(obj, String propName, propertyValue, Exception e, DataBindingListener listener, errors) {
        if (listener) {
            def error = new SimpleBindingError(obj, propName, propertyValue, e.cause ?: e)
            listener.bindingError(error, errors)
        }
    }

    private void addElementsToCollection(obj, String collectionPropertyName, Collection collection, boolean removeExistingElements = false) {
        Class propertyType = obj.metaClass.getMetaProperty(collectionPropertyName).type
        def referencedType = getReferencedTypeForCollection(collectionPropertyName, obj)
        def coll = initializeCollection(obj, collectionPropertyName, propertyType, !removeExistingElements)
        if (removeExistingElements == true) {
            coll.clear()
        }
        for (element in collection) {
            if (element == null || referencedType == null || referencedType.isAssignableFrom(element.getClass())) {
                coll << element
            } else {
                coll << convert(referencedType, element)
            }
        }
        obj[collectionPropertyName] = coll
    }

    protected initializeProperty(obj, String propName, Class propertyType, DataBindingSource source) {
        def initializer = getPropertyInitializer(obj, propName)
        if (initializer) {
            obj[propName] = initializer.initialize()
        }
        else {
            obj[propName] = propertyType.getDeclaredConstructor().newInstance()
        }
    }

    protected ValueInitializer getPropertyInitializer(obj, String propName) {
        def initializer = getValueInitializerForField(obj, propName)
        initializer
    }

    protected ValueInitializer getValueInitializerForField(obj, String propName) {
        ValueInitializer initializer
        try {
            def field = getField(obj.getClass(), propName)
            if (field) {
                def annotation = field.getAnnotation(BindInitializer)
                if (annotation) {
                    def valueClass = getValueOfBindInitializer(annotation)
                    if (Closure.isAssignableFrom(valueClass)) {
                        Closure closure = (Closure) valueClass.newInstance(null, null)
                        initializer = new ClosureValueInitializer(initializerClosure: closure.curry(obj), targetType: field.type)
                    }
                }
            }
        } catch (Exception e) {
        }
        initializer
    }
    /**
     * @param annotation An instance of grails.databinding.BindInitializer
     * @return the value Class of the annotation
     */
    protected Class getValueOfBindInitializer(Annotation annotation) {
        assert annotation instanceof BindInitializer
        def value
        if (annotation instanceof BindInitializer) {
            value = ((BindInitializer) annotation).value()
        }
        value
    }

    protected convert(Class typeToConvertTo, value) {
        NumberFormatException scaleError = BigDecimalScaleCheck.checkOutsideMaps(value)
        if (scaleError != null) {
            throw scaleError
        }
        if (value == null || typeToConvertTo.isAssignableFrom(value?.getClass())) {
            return value
        }
        if (isBigNumberType(typeToConvertTo)) {
            checkNumberTextLength(typeToConvertTo, value)
        }
        if (conversionHelpers.containsKey(typeToConvertTo)) {
            ValueConverter converter = getConverter(typeToConvertTo, value)
            if (converter) {
                return converter.convert(value)
            }
        }
        if (conversionService?.canConvert(value.getClass(), typeToConvertTo)) {
            return conversionService.convert(value, typeToConvertTo)
        }
        if (Collection.isAssignableFrom(typeToConvertTo) && value instanceof String[]) {
            if (Set == typeToConvertTo) {
                return value as Set
            }
            if (List == typeToConvertTo) {
                return value as List
            }
        } else if (typeToConvertTo.isPrimitive() || typeToConvertTo.isArray()) {
            return value
        } else if (value instanceof Map) {
            def obj = typeToConvertTo.getDeclaredConstructor().newInstance()
            bind(obj, new SimpleMapDataBindingSource(value))
            return obj
        } else if (Enum.isAssignableFrom(typeToConvertTo) && value instanceof String) {
            return convertStringToEnum((Class<? extends Enum>) typeToConvertTo, value)
        }
        typeToConvertTo.newInstance(value)
    }

    private static boolean isBigNumberType(Class type) {
        Class elementType = type
        while (elementType.isArray()) {
            elementType = elementType.componentType
        }
        elementType == BigDecimal || elementType == BigInteger || elementType == Number
    }

    /**
     * Throws a {@code NumberFormatException} when the value holds a text of more than {@link #MAX_NUMBER_TEXT_LENGTH}
     * characters to be converted to the given type, a {@code BigDecimal}, a {@code BigInteger} or a {@code Number}, or an
     * array of one of them. The texts in an array or a collection are checked too, because a conversion service converts
     * those itself: the first element to a single number, and each element, or each comma-separated part of a text, to
     * an element of an array.
     */
    private static void checkNumberTextLength(Class type, Object value) {
        if (value instanceof CharSequence) {
            CharSequence text = (CharSequence) value
            if (text.length() > MAX_NUMBER_TEXT_LENGTH) {
                if (type.isArray()) {
                    int start = 0
                    for (int i = 0; i <= text.length(); i++) {
                        if (i == text.length() || text.charAt(i) == (char) ',') {
                            checkNumberTextLength(type.componentType, text.subSequence(start, i))
                            start = i + 1
                        }
                    }
                } else {
                    throw new NumberFormatException('A text of ' + text.length() + ' characters is not converted to a ' +
                            type.simpleName + ': the text may have at most ' + MAX_NUMBER_TEXT_LENGTH + ' characters')
                }
            }
        } else if (value instanceof Object[] || value instanceof Collection) {
            Class elementType = type.isArray() ? type.componentType : type
            Iterable elements = value instanceof Object[] ? Arrays.asList((Object[]) value) : (Collection) value
            for (element in elements) {
                checkNumberTextLength(elementType, element)
            }
        }
    }

    protected ValueConverter getConverter(Class typeToConvertTo, value) {
        def converters = conversionHelpers.get(typeToConvertTo)
        converters?.find { ValueConverter c -> c.canConvert(value) }
    }
}
