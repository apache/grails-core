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
import java.util.regex.Pattern

import groovy.transform.CompileStatic
import groovy.transform.TypeCheckingMode
import groovy.xml.slurpersupport.GPathResult
import org.codehaus.groovy.reflection.CachedMethod
import org.codehaus.groovy.runtime.InvokerHelper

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

    private static final List BIND_ALL_BINDING_INCLUDE_LIST = new BindAllBindingIncludeList()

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
    private static final Pattern INDEXED_PROPERTY_PATTERN = Pattern.compile((String) INDEXED_PROPERTY_REGEX)

    private static final ClassValue<Boolean> OVERRIDES_GET_FIELD = new ClassValue<Boolean>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> current = type; current != SimpleDataBinder; current = current.superclass) {
                try {
                    current.getDeclaredMethod('getField', Class, String)
                    return true
                } catch (NoSuchMethodException ignored) {
                    // An intermediate binder may declare the override.
                }
            }
            false
        }
    }

    // ClassValue releases the fields with their declaring class. Never cache a converter
    // here: a binding closure captures the particular target and formats can be locale specific.
    private static final ClassValue<Map<String, Field>> FIELDS = new ClassValue<Map<String, Field>>() {
        @Override
        protected Map<String, Field> computeValue(Class<?> type) {
            Map<String, Field> fields = new HashMap<>()
            for (Class<?> current = type; current != null && current != Object; current = current.superclass) {
                for (Field field : current.declaredFields) {
                    fields.putIfAbsent(field.name, field)
                }
            }
            fields
        }
    }

    /**
     * The lists, arrays and maps found to hold no {@code BigDecimal} with a scale beyond
     * {@link BigDecimalScaleCheck#MAX_SCALE} while the outermost {@link #doBind} of the thread runs. A nested object is
     * bound from a part of the value of the property that holds it, so its binding does not look into that part again.
     * {@link #convert} checks each value it converts once more, so a value changed in place while it is bound, such as
     * by a listener, is not converted either.
     */
    private static final ThreadLocal<Set<Object>> SCALE_CHECKED_CONTAINERS = new ThreadLocal<Set<Object>>()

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
        try {
            bindProperties(obj, source, filter, whiteList, blackList, listener, errors)
        } finally {
            if (outermost) {
                SCALE_CHECKED_CONTAINERS.remove()
            }
        }
    }

    private static NumberFormatException checkScale(Object value) {
        // Only containers can be visited again when binding a nested object.
        if (value instanceof Collection || value instanceof Map || value instanceof Object[]) {
            Set<Object> checked = SCALE_CHECKED_CONTAINERS.get()
            if (checked == null) {
                checked = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>())
                SCALE_CHECKED_CONTAINERS.set(checked)
            }
            return BigDecimalScaleCheck.check(value, checked)
        }
        BigDecimalScaleCheck.check(value, null)
    }

    private void bindProperties(obj, DataBindingSource source, String filter, List whiteList, List blackList, DataBindingListener listener, errors) {

        String prefix = filter ? filter + '.' : null
        def keys = source.getPropertyNames()
        for (String key in keys) {
            if (prefix == null || key.startsWith(prefix)) {
                String propName = prefix == null ? key : key.substring(prefix.length())
                def metaClass = InvokerHelper.getMetaClass(obj)
                def metaProperty = metaClass.getMetaProperty(propName)

                if (metaProperty != null) { // normal property
                    if (isOkToBind(metaProperty, whiteList, blackList)) {
                        def val = source[key]
                        def scaleError = checkScale(val)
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
                        metaProperty = metaClass.getMetaProperty(descriptor.propertyName)
                        if (metaProperty && isOkToBind(metaProperty, whiteList, blackList)) {
                            def val = source.getPropertyValue(key)
                            def scaleError = checkScale(val)
                            if (scaleError != null) {
                                addBindingError(obj, propName, val, scaleError, listener, errors)
                            } else {
                                processIndexedProperty(obj, metaProperty, descriptor, val, source, listener, errors)
                            }
                        }
                    } else if (propName.startsWith('_') && propName.length() > 1) { // boolean special handling
                        String restOfPropertyName = propName.substring(1)
                        if (!source.containsProperty(restOfPropertyName)) {
                            metaProperty = metaClass.getMetaProperty(restOfPropertyName)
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
    }

    protected boolean isOkToBind(String propName, List whiteList, List blackList) {
        // Only intrinsic runtime properties are hard-denied here. Grails-managed domain
        // properties (id, version, dateCreated, lastUpdated, errors) may still bind when
        // explicitly allowlisted (e.g. bindable: true); intrinsic runtime properties remain
        // hard-denied while Grails-managed properties follow the explicit binding allowlist.
        if (FrameworkPropertyNames.INTRINSIC_RUNTIME_PROPERTIES.contains(propName) ||
                (blackList != null && blackList.contains(propName))) {
            return false
        }
        if (whiteList == null || isBindAllBindingIncludeList(whiteList) || whiteList.contains(propName)) {
            return true
        }
        String prefix = propName + '.'
        for (Object item : whiteList) {
            String itemName = item?.toString()
            if (itemName != null && itemName.startsWith(prefix)) {
                return true
            }
        }
        false
    }

    /**
     * Marker include list meaning "bind every eligible property". Used when an
     * explicit exclude-only bind must not intersect the class allowlist.
     */
    protected static List getBindAllBindingIncludeList() {
        BIND_ALL_BINDING_INCLUDE_LIST
    }

    protected static boolean isBindAllBindingIncludeList(List includeList) {
        includeList.is(BIND_ALL_BINDING_INCLUDE_LIST)
    }

    private static final class BindAllBindingIncludeList extends ArrayList {
    }

    protected boolean isOkToBind(MetaProperty property, List whitelist, List blacklist) {
        isOkToBind(property.name, whitelist, blacklist) &&
                (property.type != null) &&
                !Modifier.isStatic(property.modifiers) &&
                !(ClassLoader.isAssignableFrom(property.type) || ProtectionDomain.isAssignableFrom(property.type) || MetaProperty.isAssignableFrom(property.type) || CachedMethod.isAssignableFrom(property.type))
    }

    protected IndexedPropertyReferenceDescriptor getIndexedPropertyReferenceDescriptor(propName) {
        IndexedPropertyReferenceDescriptor descriptor
        String name = propName.toString()
        if (!name.contains('[')) {
            return null
        }
        def matcher = INDEXED_PROPERTY_PATTERN.matcher(name)
        if (matcher.find()) {
            def indexedPropertyName = matcher.group(1)
            def index = matcher.group(2)
            if (index.size() > 2 && ((index.startsWith("'") && index.endsWith("'")) || (index.startsWith('"') && index.endsWith('"')))) {
                index = index.substring(1, index.length() - 1)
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
                        indexedInstance = instantiateAndBindOrUseMapConstructor(genericType, (Map) val, listener)
                        if (indexedInstance != null) {
                            addElementToCollectionAt(obj, propName, collectionInstance, index, indexedInstance)
                        }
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
            // Map.put rather than mapInstance[index] = ...: on Groovy 5 a String subscript on a Map
            // resolves as property access, so an index such as "properties" would throw
            // ReadOnlyPropertyException instead of storing the entry.
            Map mapInstance = initializeMap(obj, propName)
            if (mapInstance.size() < autoGrowCollectionLimit || mapInstance.containsKey(indexedPropertyReferenceDescriptor.index)) {
                def referencedType = getReferencedTypeForCollection(propName, obj)
                if (referencedType != null) {
                    if (val instanceof Map) {
                        def indexedInstance = instantiateAndBindOrUseMapConstructor(referencedType, (Map) val, listener)
                        if (indexedInstance != null) {
                            mapInstance.put(indexedPropertyReferenceDescriptor.index, indexedInstance)
                        }
                    } else if (val instanceof DataBindingSource) {
                        def indexedInstance = referencedType.getDeclaredConstructor().newInstance()
                        bind(indexedInstance, val, listener)
                        mapInstance.put(indexedPropertyReferenceDescriptor.index, indexedInstance)
                    } else {
                        mapInstance.put(indexedPropertyReferenceDescriptor.index, convert(referencedType, val))
                    }
                } else {
                    mapInstance.put(indexedPropertyReferenceDescriptor.index, val)
                }
            }
        }
    }

    protected Object instantiateAndBindOrUseMapConstructor(Class referencedType, Map values, DataBindingListener listener) {
        def instance
        try {
            instance = referencedType.getDeclaredConstructor().newInstance()
        } catch (NoSuchMethodException | IllegalAccessException ignored) {
            return newInstanceFromMapArguments(referencedType, values)
        }
        bind(instance, new SimpleMapDataBindingSource(values), listener)
        instance
    }

    /**
     * Invoke a {@code Map} constructor without calling Groovy's
     * {@code Class.newInstance(Map)}. Under {@code @CompileStatic} with
     * invokedynamic disabled that extension is not selected, so nested
     * objects with only a Map constructor are left unbound.
     */
    protected Object newInstanceFromMapArguments(Class referencedType, Map values) {
        // Pass an Object[] so CompileStatic cannot treat the Map as named
        // arguments or coerce it to a multi-arg constructor signature.
        InvokerHelper.invokeConstructorOf(referencedType, new Object[] { values })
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
        if (!OVERRIDES_GET_FIELD.get(getClass())) {
            return FIELDS.get(clazz).get(fieldName)
        }
        // Give the override a chance to select the field at each level of the target hierarchy.
        try {
            return clazz.getDeclaredField(fieldName)
        } catch (NoSuchFieldException ignored) {
            Class parent = clazz.superclass
            return parent == null || parent == Object ? null : getField(parent, fieldName)
        }
    }

    protected ValueConverter getValueConverterForField(obj, String propName) {
        ValueConverter converter
        try {
            def field = getField(obj.getClass(), propName)
            if (field != null) {
                def annotation = field.getAnnotation(BindUsing)
                if (annotation != null) {
                    def valueClass = getValueOfBindUsing(annotation)
                    if (Closure.isAssignableFrom(valueClass)) {
                        Closure closure = (Closure) valueClass.newInstance(null, null)
                        converter = new ClosureValueConverter(converterClosure: closure.curry(obj), targetType: field.type)
                    }
                } else {
                    annotation = field.getAnnotation(BindingFormat)
                    if (annotation != null) {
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
        def annotation = obj.getClass().getAnnotation(BindUsing)
        if (annotation != null) {
            def valueClass = getValueOfBindUsing(annotation)
            if (BindingHelper.isAssignableFrom(valueClass)) {
                BindingHelper dataConverter = (BindingHelper) valueClass.getDeclaredConstructor().newInstance()
                return converterForHelper(dataConverter, obj, propName)
            }
        }
        null
    }

    // Keep Groovy's closure capture of the target and name off the unannotated path.
    private static ValueConverter converterForHelper(BindingHelper helper, Object target, String name) {
        new ClosureValueConverter(converterClosure: { DataBindingSource source -> helper.getPropertyValue(target, name, source) })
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
        } catch (IllegalArgumentException ignored) {
            // intentional: an unmatched value cannot be converted to the enum
        }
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
        Class propertyType
        MetaMethod propertyGetter
        if (metaProperty instanceof MetaBeanProperty) {
            def mbp = (MetaBeanProperty) metaProperty
            propertyGetter = mbp.getter
            propertyType = propertyGetter == null ? mbp.field?.type : propertyGetter.returnType
            if (propertyType != null && (propertyType.interface || Modifier.isAbstract(propertyType.modifiers))) {
                propertyType = mbp.field?.type
            }
        }
        if (propertyType == null || propertyType === Object) {
            propertyType = metaProperty.type
            if (propertyType == null || propertyType === Object) {
                propertyType = getField(obj.getClass(), propName)?.type ?: Object
            }
        }
        if (propertyValue == null || propertyType === Object || propertyType.isInstance(propertyValue)) {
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
        } catch (Exception ignored) {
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
        } else if (value instanceof String) {
            if (typeToConvertTo == Integer) {
                return Integer.valueOf(value)
            }
            if (typeToConvertTo == Long) {
                return Long.valueOf(value)
            }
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
        for (ValueConverter converter : conversionHelpers.get(typeToConvertTo)) {
            if (converter.canConvert(value)) {
                return converter
            }
        }
        null
    }
}
