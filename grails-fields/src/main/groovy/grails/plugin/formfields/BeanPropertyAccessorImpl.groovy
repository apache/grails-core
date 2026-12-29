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
package grails.plugin.formfields

import java.util.regex.Pattern

import groovy.transform.Canonical
import groovy.transform.CompileStatic
import groovy.transform.MapConstructor
import groovy.transform.Memoized
import groovy.transform.TupleConstructor

import org.springframework.validation.FieldError

import grails.core.GrailsApplication
import grails.gorm.Entity
import grails.gorm.validation.ConstrainedProperty
import grails.util.GrailsClassUtils
import grails.util.GrailsNameUtils
import grails.validation.Validateable
import grails.web.databinding.WebDataBinding
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.gorm.GormValidateable
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.scaffolding.model.property.Constrained

// Groovy 6.0.0-beta-2: @Canonical no longer auto-generates @MapConstructor
// under @CompileStatic, so the named-argument call site in
// `BeanPropertyAccessorFactory.resolvePropertyFromPath` (`new BeanPropertyAccessorImpl(params)`)
// can't bind to a constructor and the compiler reports
// "Target constructor for constructor call expression hasn't been set".
// Declaring @MapConstructor explicitly restores the Groovy 4 / 5 behaviour
// without changing the positional @TupleConstructor or @Canonical-generated
// toString / equals / hashCode contract.
@CompileStatic
@Canonical
@MapConstructor
@TupleConstructor(includes = ['beanType', 'propertyName', 'propertyType'])
// The map constructor is declared rather than left to @TupleConstructor. Groovy 5 adds a
// LinkedHashMap constructor only because the first declared property, rootBean, is an Object
// that `includes` leaves out; Groovy 6 decides from the included properties and adds none, so
// new BeanPropertyAccessorImpl(params) in BeanPropertyAccessorFactory would no longer compile.
// With @MapConstructor both versions generate the same BeanPropertyAccessorImpl(Map).
@MapConstructor
class BeanPropertyAccessorImpl implements BeanPropertyAccessor {

    private static final Pattern INDEX_PATTERN = Pattern.compile(/\[(.+)\]/)

    Object rootBean
    Class rootBeanType
    Class beanType
    String pathFromRoot
    String propertyName
    Class propertyType
    Constrained constraints
    Object value
    PersistentProperty domainProperty
    PersistentEntity entity
    GrailsApplication grailsApplication

    @Memoized
    private boolean convertBlanksToNull() {
        getDataBindingConfigParamValue('convertEmptyStringsToNull') && getDataBindingConfigParamValue('trimStrings')
    }

    /**
     * Returns the effective value of a a boolean config param from the <code>grails.databinding</code> node
     * @param paramName
     * @param defaultParamValue if the param doesn't exist, use this as the default value
     * @return
     */
    private boolean getDataBindingConfigParamValue(String paramName, boolean defaultParamValue = true) {
        grailsApplication.config.getProperty("grails.databinding.$paramName", Boolean, defaultParamValue)
    }

    private boolean getAddPathFromRoot() {
        grailsApplication.config.getProperty('grails.plugin.fields.i18n.addPathFromRoot', Boolean, false)
    }

    List<Class> getBeanSuperclasses() {
        getSuperclassesAndInterfaces(beanType)
    }

    List<Class> getPropertyTypeSuperclasses() {
        getSuperclassesAndInterfaces(propertyType)
    }

    List<String> getLabelKeys() {
        List<String> labelKeys = new ArrayList<>(3)

        addLabelKey(labelKeys, stripIndexes(GrailsNameUtils.getPropertyName(rootBeanType.simpleName) + '.' + pathFromRoot + '.label'))
        if (addPathFromRoot) {
            addLabelKey(labelKeys, stripIndexes(pathFromRoot + '.label'))
        }
        addLabelKey(labelKeys, GrailsNameUtils.getPropertyName(beanType.simpleName) + '.' + propertyName + '.label')

        return labelKeys
    }

    /**
     * Removes the indexes of a label key built from a property path, such as {@code [0]}.
     */
    protected static String stripIndexes(String labelKey) {
        // Few paths are indexed, and matching one that is not still allocates
        labelKey.indexOf('[') < 0 ? labelKey : INDEX_PATTERN.matcher(labelKey).replaceAll('')
    }

    protected static void addLabelKey(List<String> labelKeys, String labelKey) {
        if (!labelKeys.contains(labelKey)) {
            labelKeys.add(labelKey)
        }
    }

    String getDefaultLabel() {
        GrailsNameUtils.getNaturalName(propertyName)
    }

    List<FieldError> getErrors() {
        if (rootBean instanceof Validateable) {
            return (rootBean as Validateable).errors.getFieldErrors(pathFromRoot)
        } else if (rootBean instanceof GormValidateable) {
            return (rootBean as GormValidateable).errors.getFieldErrors(pathFromRoot)
        }
        return []
    }

    boolean isRequired() {
        if (propertyType in [Boolean, boolean]) {
            false
        } else if (propertyType == String) {
            // if the property prohibits nulls and blanks are converted to nulls, then blanks will be prohibited even if a blank
            // constraint does not exist
            boolean hasBlankConstraint = constraints?.hasAppliedConstraint(ConstrainedProperty.BLANK_CONSTRAINT)
            boolean blanksImplicitlyProhibited = !hasBlankConstraint && !constraints?.nullable && convertBlanksToNull()
            !constraints?.nullable && (!constraints?.blank || blanksImplicitlyProhibited)
        } else {
            !constraints?.nullable
        }
    }

    boolean isInvalid() {
        !errors.isEmpty()
    }

    private static List<Class<?>> getAllSuperclasses(Class<?> clazz) {
        List<Class<?>> superclasses = []
        Class<?> current = clazz
        while ((current = current.getSuperclass()) != null) {
            superclasses.add(current)
        }
        return superclasses
    }

    protected static List<Class> getSuperclassesAndInterfaces(Class type) {
        List<Class> superclasses = []
        superclasses.addAll(getAllSuperclasses(org.springframework.util.ClassUtils.resolvePrimitiveIfNecessary(type)))
        for (Class<?> interfaceCls : GrailsClassUtils.getAllInterfacesForClass(type)) {
            String name = interfaceCls.name
            if (!name.contains('$') && interfaceCls.package != GormEntity.package) {
                superclasses.add(interfaceCls)
            }
        }
        superclasses.removeAll([Object, GroovyObject, Serializable, Cloneable, Comparable, WebDataBinding, DirtyCheckable, Entity])
        return superclasses.unique()
    }
}
