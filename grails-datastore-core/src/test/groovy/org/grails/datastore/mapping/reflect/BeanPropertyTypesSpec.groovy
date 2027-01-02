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
package org.grails.datastore.mapping.reflect

import java.beans.PropertyDescriptor
import java.util.concurrent.Callable

import spock.lang.Specification
import spock.lang.Unroll

import org.springframework.beans.BeanUtils

import org.grails.datastore.mapping.model.config.ShapeBook
import org.grails.datastore.mapping.model.config.ShapeOwner
import org.grails.datastore.mapping.model.config.ShapePetBoolean
import org.grails.datastore.mapping.model.config.ShapePetCovariant
import org.grails.datastore.mapping.model.config.ShapePetDefaultMethod
import org.grails.datastore.mapping.model.config.ShapePetGeneric
import org.grails.datastore.mapping.model.config.ShapePetGetterOnly
import org.grails.datastore.mapping.model.config.ShapePetInheritedChild
import org.grails.datastore.mapping.model.config.ShapePetInterfaceTyped
import org.grails.datastore.mapping.model.config.ShapePetObjectTyped
import org.grails.datastore.mapping.model.config.ShapePetOverloadedSetter
import org.grails.datastore.mapping.model.config.ShapePetPlainAccessor
import org.grails.datastore.mapping.model.config.ShapePetStaticGetter
import org.grails.datastore.mapping.model.config.ShapePetStaticSetter
import org.grails.datastore.mapping.model.config.ShapePetTrait
import org.grails.datastore.mapping.model.config.ShapePetTraitWriteOnly
import org.grails.datastore.mapping.model.config.ShapePetTransient
import org.grails.datastore.mapping.model.config.ShapePetWriteOnly

/**
 * Verifies that {@link BeanPropertyTypes} finds the properties Spring's
 * {@link BeanUtils#getPropertyDescriptors(Class)} finds, in the same order and with the same types,
 * for the shapes a class can declare a property in, and looks one up by name as
 * {@link BeanUtils#getPropertyDescriptor(Class, String)} does.
 */
class BeanPropertyTypesSpec extends Specification {

    @Unroll
    void 'finds the properties Spring finds for #type.simpleName'() {
        expect:
        BeanPropertyTypes.of(type) == springPropertyTypes(type)

        where:
        type << [ShapeOwner, ShapeBook, ShapePetBoolean, ShapePetCovariant, ShapePetDefaultMethod, ShapePetGeneric,
                 ShapePetGetterOnly, ShapePetInheritedChild, ShapePetInterfaceTyped, ShapePetObjectTyped,
                 ShapePetOverloadedSetter, ShapePetPlainAccessor, ShapePetStaticGetter, ShapePetStaticSetter, ShapePetTrait,
                 ShapePetTraitWriteOnly, ShapePetTransient, ShapePetWriteOnly, ReadOnlyResources, SeveralSetters,
                 NarrowingSubclass, ResolvedInterfaceStaticSetter, StaticSetterInterfaceImplementation, RecordAccessors,
                 Thread, java.net.URL, Class, ArrayList, Callable]
    }

    @Unroll
    void 'looks up property #name of #type.simpleName as Spring does'() {
        expect:
        BeanPropertyTypes.getPropertyType(type, name) == BeanUtils.getPropertyDescriptor(type, name)?.propertyType

        where:
        [type, name] << [[ShapePetBoolean, ShapePetGeneric, SeveralSetters, RecordAccessors],
                         ['owner', 'Owner', 'OWNER', 'URL', 'uRL', 'url', 'holder', 'active', 'value', 'Value', 'count', 'label', 'x', '']]
                .combinations()
    }

    void 'a property name of null is no property'() {
        expect:
        BeanPropertyTypes.getPropertyType(ShapePetBoolean, null) == null
    }

    void 'counts the properties a value of a type can be assigned to, leaving out those of type Object'() {
        expect: 'owner and the transient cachedOwner, but not the Object of another class'
        BeanPropertyTypes.countPropertiesAssignableFrom(ShapePetTransient, ShapeOwner) == 2
        BeanPropertyTypes.countPropertiesAssignableFrom(ShapePetObjectTyped, ShapeOwner) == 1

        and: 'a supertype of the value type counts, a subtype does not'
        BeanPropertyTypes.countPropertiesAssignableFrom(ShapePetInterfaceTyped, ShapeOwner) == 2
        BeanPropertyTypes.countPropertiesAssignableFrom(ShapePetPlainAccessor, Object) == 0
    }

    private static Map<String, Class<?>> springPropertyTypes(Class<?> type) {
        Map<String, Class<?>> types = [:]
        for (PropertyDescriptor descriptor : BeanUtils.getPropertyDescriptors(type)) {
            types[descriptor.name] = descriptor.propertyType
        }
        types
    }

    static class ReadOnlyResources {
        ClassLoader getLoader() { null }
        AutoCloseable getResource() { null }
        AutoCloseable getWritableResource() { null }
        void setWritableResource(AutoCloseable resource) { }
        java.security.ProtectionDomain getDomain() { null }
    }

    static class SeveralSetters {
        Number getValue() { null }
        void setValue(Integer value) { }
        void setValue(Number value) { }
        void setValue(String value) { }
        void setCount(Long count) { }
        void setCount(String count) { }
        AutoCloseable getHandle() { null }
        void setHandle(String handle) { }
        void setHandle(StringBuilder handle) { }
    }

    static class NarrowingBase<T> {
        T getItem() { null }
        void setItem(T item) { }
    }

    static class NarrowingSubclass extends NarrowingBase<String> {
        @Override
        String getItem() { null }
    }

    interface StaticSetterInterface<T> {
        static void setShared(Object shared) { }
        T getLabel()
    }

    static class ResolvedInterfaceStaticSetter implements StaticSetterInterface<String> {
        String getLabel() { null }
    }

    abstract static class StaticSetterInterfaceImplementation implements StaticSetterInterface<Integer> {
    }

    static class RecordAccessors {
        private final int x = 1
        private final String label = 'a'

        int x() { x }

        String label() { label }

        String unrelated() { null }
    }
}
