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

import org.codehaus.groovy.reflection.ClassInfo
import spock.lang.Specification

class StaticPropertyFetcherSpec extends Specification {

    void 'static accessors and fields work before Groovy creates a metaclass'() {
        given:
        def info = ClassInfo.getClassInfo(ColdProperties)
        assert info.metaClassForClass == null

        expect:
        ClassPropertyFetcher.getStaticPropertyValue(ColdProperties, 'namespace', String) == 'getter'
        ClassPropertyFetcher.getStaticPropertyValue(ColdProperties, 'scope', String) == 'field'
        ClassPropertyFetcher.getStaticPropertyValue(ColdProperties, 'inherited', String) == 'parent'
        ClassPropertyFetcher.getStaticPropertyValue(ColdProperties, 'enabled', Boolean)
        ClassPropertyFetcher.getStaticPropertyValue(ColdProperties, 'namespace', Integer) == null
        ClassPropertyFetcher.getStaticPropertyValue(ColdProperties, 'nullable', String) == null
        info.metaClassForClass == null
    }

    void 'a dynamic static getter can add a property and replace a previously read getter'() {
        given:
        assert ClassPropertyFetcher.getStaticPropertyValue(DynamicProperties, 'scope', String) == 'original'

        when:
        DynamicProperties.metaClass.static.getScope = { -> 'replacement' }
        DynamicProperties.metaClass.static.getExtra = { -> 'added' }

        then:
        ClassPropertyFetcher.getStaticPropertyValue(DynamicProperties, 'scope', String) == 'replacement'
        ClassPropertyFetcher.getStaticPropertyValue(DynamicProperties, 'extra', String) == 'added'
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(DynamicProperties, 'extra', String) == ['added']

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(DynamicProperties)
    }

    void 'missing properties, instance members and private static fields retain Groovy lookup semantics'() {
        expect:
        ClassPropertyFetcher.getStaticPropertyValue(FallbackProperties, 'instance', String) == null
        ClassPropertyFetcher.getStaticPropertyValue(FallbackProperties, 'missing', String) == null
        ClassPropertyFetcher.getStaticPropertyValue(FallbackProperties, 'internal', String) == 'private'
    }

    void 'a subclass sees a dynamic replacement of an inherited real getter on its first read'() {
        given:
        DynamicParent.metaClass.static.getScope = { -> 'inherited replacement' }

        expect:
        ClassPropertyFetcher.getStaticPropertyValue(DynamicChild, 'scope', String) == 'inherited replacement'

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(DynamicChild)
        GroovySystem.metaClassRegistry.removeMetaClass(DynamicParent)
    }

    void 'a failing getter is invoked once and propagates its exception'() {
        when:
        ClassPropertyFetcher.getStaticPropertyValue(ThrowingProperties, 'scope', String)

        then:
        def failure = thrown(IllegalStateException)
        failure.message == 'read 1'
    }

    void 'hierarchy reads use backing values in base to derived order'() {
        expect:
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(ChildProperties, 'labels', List) == [['base'], ['child']]
        ClassInfo.getClassInfo(ChildProperties).metaClassForClass == null
    }

    static class ParentProperties {
        static String inherited = 'parent'
    }

    static class ColdProperties extends ParentProperties {
        public static String scope = 'field'
        static String namespace = 'field'
        static String getNamespace() { 'getter' }
        static boolean isEnabled() { true }
        static String getNullable() { null }
    }

    static class DynamicProperties {
        static String getScope() { 'original' }
    }

    static class DynamicParent {
        static String getScope() { 'original' }
    }

    static class DynamicChild extends DynamicParent {}

    static class FallbackProperties {
        String instance
        private static String internal = 'private'
    }

    static class ThrowingProperties {
        private static int reads

        static String getScope() {
            throw new IllegalStateException("read ${++reads}")
        }
    }

    static class BaseProperties {
        static List labels = ['base']
    }

    static class ChildProperties extends BaseProperties {
        static List labels = ['child']
        static List getLabels() { ['getter'] }
    }
}
