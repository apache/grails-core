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

import java.beans.Introspector
import java.beans.PropertyDescriptor
import java.beans.SimpleBeanInfo
import java.nio.file.Files
import java.nio.file.Path

import javax.tools.ToolProvider

import groovy.runtime.metaclass.org.grails.datastore.mapping.reflect.ConventionPropertiesMetaClass
import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.codehaus.groovy.reflection.ClassInfo
import spock.lang.Specification
import spock.lang.TempDir

class StaticPropertyFetcherSpec extends Specification {

    @TempDir
    Path fixtures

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

    void 'a missing static property is answered without creating a metaclass'() {
        given:
        def info = ClassInfo.getClassInfo(MissingChild)
        def parentInfo = ClassInfo.getClassInfo(MissingParent)
        def interfaceInfo = ClassInfo.getClassInfo(MissingContract)
        assert info.metaClassForClass == null

        expect:
        ClassPropertyFetcher.getStaticPropertyValue(MissingChild, 'namespace', String) == null
        ClassPropertyFetcher.getStaticPropertyValue(MissingChild, 'instance', String) == null
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(MissingChild, 'mapping', Closure) == []
        ClassPropertyFetcher.getPropertyType(MissingChild, 'lazyInit') == null
        info.metaClassForClass == null
        parentInfo.metaClassForClass == null
        interfaceInfo.metaClassForClass == null
    }

    void 'a missing property does not create the metaclass of an interface once the class has a metaclass'() {
        given:
        def fetcher = ClassPropertyFetcher.forClass(FetchedProperties)
        assert ClassInfo.getClassInfo(FetchedProperties).metaClassForClass != null

        expect:
        fetcher.getStaticPropertyValue('missing', String) == null
        fetcher.getStaticPropertyValue('scope', String) == 'scope'
        ClassPropertyFetcher.getStaticPropertyValue(FetchedProperties, 'missing', String) == null
        fetcher.getStaticPropertyValuesFromInheritanceHierarchy('missing', String) == []
        ClassInfo.getClassInfo(FetchedContract).metaClassForClass == null
    }

    void 'a property type is found for every kind of declared property'() {
        expect:
        ClassPropertyFetcher.getPropertyType(type, name) == expected

        where:
        type               | name        || expected
        TypedProperties    | 'instance'  || Integer
        TypedProperties    | 'fixed'     || Long
        TypedProperties    | 'computed'  || BigDecimal
        TypedProperties    | 'active'    || boolean
        TypedProperties    | 'writeOnly' || String
        TypedProperties    | 'internal'  || String
        TypedProperties    | 'constant'  || String
        TypedProperties    | 'URL'       || URL
        TypedProperties    | 'lower'     || String
        TypedProperties    | 'class'     || Class
        TypedChild         | 'instance'  || Integer
        TypedProperties    | 'missing'   || null
        TypedProperties    | ''          || null
    }

    void 'a static property added to a class is seen after it was missing'() {
        given:
        assert ClassPropertyFetcher.getStaticPropertyValue(LateProperties, 'extra', String) == null
        assert ClassPropertyFetcher.getPropertyType(LateProperties, 'extra') == null

        when:
        LateProperties.metaClass.static.getExtra = { -> 'added' }

        then:
        ClassPropertyFetcher.getStaticPropertyValue(LateProperties, 'extra', String) == 'added'
        ClassPropertyFetcher.getPropertyType(LateProperties, 'extra') != null

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(LateProperties)
    }

    void 'a static property added to a #kind is inherited by a class without a metaclass'() {
        given:
        assert ClassPropertyFetcher.getStaticPropertyValue(child, 'extra', String) == null

        when:
        customized.metaClass.static.getExtra = { -> 'inherited' }

        then: 'whatever Groovy itself answers for the child'
        def property = GroovySystem.metaClassRegistry.getMetaClass(child).getMetaProperty('extra')
        property != null
        ClassPropertyFetcher.getStaticPropertyValue(child, 'extra', String) == 'inherited'
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(child, 'extra', String).contains('inherited')

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(child)
        GroovySystem.metaClassRegistry.removeMetaClass(customized)

        where:
        kind                   | child                | customized
        'superclass'           | LateChild            | LateParent
        'interface'            | LateImplementor      | LateContract
        'superclass interface' | LateImplementorChild | LateParentContract
    }

    void 'a static getter dynamically replaced on a superclass is inherited while metaclasses are expandos globally'() {
        given:
        def registry = GroovySystem.metaClassRegistry
        def handle = registry.metaClassCreationHandler
        registry.metaClassCreationHandle = ExpandoMetaClassCreationHandle.instance

        expect: 'an expando that nothing changed is as good as none'
        registry.getMetaClass(ExpandoParent) instanceof ExpandoMetaClass
        ClassPropertyFetcher.getStaticPropertyValue(ExpandoChild, 'extra', String) == null
        ClassPropertyFetcher.getStaticPropertyValue(ExpandoChild, 'scope', String) == 'original'
        ClassInfo.getClassInfo(ExpandoChild).metaClassForClass == null

        when:
        ExpandoParent.metaClass.static.getScope = { -> 'replacement' }
        ExpandoParent.metaClass.static.getExtra = { -> 'added' }

        then:
        ClassPropertyFetcher.getStaticPropertyValue(ExpandoChild, 'scope', String) == 'replacement'
        ClassPropertyFetcher.getStaticPropertyValue(ExpandoChild, 'extra', String) == 'added'

        cleanup:
        registry.removeMetaClass(ExpandoChild)
        registry.removeMetaClass(ExpandoParent)
        registry.metaClassCreationHandle = handle
    }

    void 'a custom metaclass creation handle is always asked'() {
        given:
        def registry = GroovySystem.metaClassRegistry
        def handle = registry.metaClassCreationHandler
        registry.metaClassCreationHandle = new AddingCreationHandle()

        expect:
        ClassPropertyFetcher.getStaticPropertyValue(HandledProperties, 'scope', String) == 'convention'

        cleanup:
        registry.metaClassCreationHandle = handle
        registry.removeMetaClass(HandledProperties)
    }

    void 'a metaclass found by the Groovy naming convention is always asked'() {
        expect:
        ClassPropertyFetcher.getStaticPropertyValue(ConventionProperties, 'scope', String) == 'convention'
        ClassPropertyFetcher.getStaticPropertyValue(ConventionProperties, 'missing', String) == null
    }

    void 'a property added by an extension module is found'() {
        expect:
        ClassPropertyFetcher.getStaticPropertyValue(type, 'extended', String) == 'static extension'
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(type, 'extended', String).contains('static extension')
        ClassPropertyFetcher.getPropertyType(type, 'extended') == String
        ClassPropertyFetcher.getPropertyType(type, 'extendedInstance') == Integer
        ClassPropertyFetcher.getStaticPropertyValue(type, 'extendedInstance', Integer) == null

        where:
        type << [ExtendedProperties, ExtendedChild]
    }

    void 'static members that are not public properties keep the answer Groovy gives'() {
        expect:
        ClassPropertyFetcher.getStaticPropertyValue(type, name, Object) == expected
        ClassPropertyFetcher.getStaticPropertyValue(type, name, Object) ==
                GroovySystem.metaClassRegistry.getMetaClass(type).getMetaProperty(name)?.getProperty(type)

        where:
        type           | name            || expected
        VisibleParent  | 'privateField'  || 'private'
        VisibleParent  | 'guardedField'  || 'protected'
        VisibleParent  | 'packageField'  || 'package'
        VisibleParent  | 'guardedGetter' || 'protected getter'
        VisibleChild   | 'privateField'  || null
        VisibleChild   | 'guardedField'  || 'protected'
        VisibleChild   | 'packageField'  || 'package'
        VisibleChild   | 'constant'      || 'constant'
        VisibleChild   | 'lower'         || 'lower case accessor'
    }

    void 'a static trait property is read from the class that implements the trait'() {
        expect:
        ClassPropertyFetcher.getStaticPropertyValue(TraitChild, 'missing', String) == null
        ClassInfo.getClassInfo(TraitChild).metaClassForClass == null

        and: 'reading the value initializes the class, for which the trait itself needs a metaclass'
        ClassPropertyFetcher.getStaticPropertyValue(TraitProperties, 'fromTrait', String) == 'trait'
        ClassPropertyFetcher.getStaticPropertyValue(TraitChild, 'fromTrait', String) == 'trait'
    }

    void 'hierarchy reads give the same values before and after Groovy creates the metaclasses'() {
        when:
        def cold = ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(type, name, Object)
        def untouched = ClassInfo.getClassInfo(type).metaClassForClass == null
        GroovySystem.metaClassRegistry.getMetaClass(type)
        GroovySystem.metaClassRegistry.getMetaClass(type.superclass)
        def warm = ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(type, name, Object)

        then:
        cold == expected
        warm == expected
        untouched == reflective

        where:
        type              | name       || expected                | reflective
        HierarchyInherits | 'getter'   || ['getter', 'getter']    | true
        HierarchyMissing  | 'missing'  || []                      | true
        HierarchyOwn      | 'property' || ['base', 'own']         | true
        HierarchyGap      | 'property' || ['base', 'base']        | true
        HierarchyConstant | 'property' || ['base', 'constant']    | false
        HierarchyOpen     | 'open'     || ['open', 'open']        | false
    }

    void 'a static field next to #accessors reads the same before and after Groovy creates the metaclass'() {
        given: 'a Java class of its own class loader, for which no metaclass can exist yet'
        def loader = compileFixture("""
            public class Fixture extends Parent {
                public static String scope = "field";
                $members
            }
            class Parent {
                $inherited
            }
        """)
        def fixture = loader.loadClass('Fixture')
        def info = ClassInfo.getClassInfo(fixture)
        assert info.metaClassForClass == null

        when:
        def cold = ClassPropertyFetcher.getStaticPropertyValue(fixture, 'scope', Object)
        def untouched = info.metaClassForClass == null
        GroovySystem.metaClassRegistry.getMetaClass(fixture)
        def warm = ClassPropertyFetcher.getStaticPropertyValue(fixture, 'scope', Object)

        then:
        cold == expected
        warm == expected
        untouched == reflective

        cleanup:
        loader?.close()

        where:
        accessors                       | members                                                    | inherited                                       || expected | reflective
        'no accessor'                   | ''                                                         | ''                                              || 'field'  | true
        'an unrelated accessor'         | 'public String getOther() { return "other"; }'             | ''                                              || 'field'  | true
        'an instance getter'            | 'public String getScope() { return "getter"; }'            | ''                                              || null     | false
        'an instance is getter'         | 'public boolean isScope() { return true; }'                | ''                                              || null     | false
        'an inherited instance getter'  | ''                                                         | 'public String getScope() { return "getter"; }' || null     | false
        'a lower case static getter'    | 'public static String getscope() { return "lower"; }'      | ''                                              || 'lower'  | false
        'a static getter'               | 'public static String getScope() { return "getter"; }'     | ''                                              || 'getter' | true
    }

    void 'hierarchy reads of a class with #members agree with Groovy'() {
        given:
        def loader = compileFixture("""
            public class Fixture {
                $members
            }
        """)
        def fixture = loader.loadClass('Fixture')
        assert ClassInfo.getClassInfo(fixture).metaClassForClass == null

        when:
        def cold = ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(fixture, 'scope', String)
        GroovySystem.metaClassRegistry.getMetaClass(fixture)
        def warm = ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(fixture, 'scope', String)

        then:
        cold == expected
        warm == expected

        cleanup:
        loader?.close()

        where:
        members                                                                                              || expected
        'public static String scope = "field";'                                                              || ['field']
        'public static String scope = "field"; public String getScope() { return "getter"; }'                || []
        'public static String scope = "field"; public static String getScope() { return "getter"; }'         || ['field']
        'public static String getScope() { return "getter"; } public static void setScope(Integer scope) {}' || null
    }

    void 'a property that only a BeanInfo of the #owner names is found'() {
        given:
        assert ClassInfo.getClassInfo(type).metaClassForClass == null

        expect:
        ClassPropertyFetcher.getPropertyType(type, 'scope') == String
        ClassPropertyFetcher.getStaticPropertyValue(type, 'scope', String) == 'described'
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(type, 'scope', String) == values
        ClassPropertyFetcher.forClass(type).getStaticPropertyValue('scope', String) == 'described'
        ClassPropertyFetcher.getStaticPropertyValue(type, 'missing', String) == null

        where:
        owner        | type           || values
        'class'      | Described      || ['described']
        'superclass' | DescribedChild || ['described', 'described']
    }

    void 'a BeanInfo replaces the getter of a property'() {
        given:
        assert ClassInfo.getClassInfo(Redescribed).metaClassForClass == null

        when:
        def cold = ClassPropertyFetcher.getStaticPropertyValue(Redescribed, 'scope', String)

        then:
        cold == GroovySystem.metaClassRegistry.getMetaClass(Redescribed).getMetaProperty('scope').getProperty(Redescribed)
    }

    void 'a BeanInfo is also found on the search path of the Introspector'() {
        given:
        def searchPath = Introspector.beanInfoSearchPath
        def loader = compileBeanInfoFixture()
        // The BeanInfo of the search path is loaded by the class loader of the bean
        def bean = loader.loadClass('beaninfos.Fixture$Bean')
        compileBeanInfo('searched', fixtures)

        when:
        Introspector.beanInfoSearchPath = ['searched'] as String[]

        then:
        ClassPropertyFetcher.getStaticPropertyValue(bean, 'scope', String) == 'searched'
        ClassPropertyFetcher.getPropertyType(bean, 'scope') == String

        cleanup:
        Introspector.beanInfoSearchPath = searchPath
        loader?.close()
    }

    void 'an existing metaclass keeps the property of a BeanInfo that has left the search path of the Introspector'() {
        given:
        def searchPath = Introspector.beanInfoSearchPath
        def loader = compileBeanInfoFixture()
        def bean = loader.loadClass('beaninfos.Fixture$Bean')
        compileBeanInfo('searched', fixtures)

        when: 'the metaclass is created while the BeanInfo is on the search path'
        Introspector.beanInfoSearchPath = ['searched'] as String[]
        def before = ClassPropertyFetcher.getStaticPropertyValue(bean, 'scope', String)
        def metaClass = ClassInfo.getClassInfo(bean).metaClassForClass
        Introspector.beanInfoSearchPath = searchPath

        then:
        before == 'searched'
        metaClass != null
        ClassPropertyFetcher.getStaticPropertyValue(bean, 'scope', String) == 'searched'
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(bean, 'scope', String) == ['searched']
        ClassPropertyFetcher.getPropertyType(bean, 'scope') == String
        ClassPropertyFetcher.getPropertyType(bean, 'level') == Integer
        ClassPropertyFetcher.forClass(bean).getStaticPropertyValue('scope', String) == 'searched'
        ClassPropertyFetcher.getStaticPropertyValue(bean, 'missing', String) == null
        ClassPropertyFetcher.getPropertyType(bean, 'missing') == null
        ClassInfo.getClassInfo(bean).metaClassForClass.is(metaClass)

        cleanup:
        Introspector.beanInfoSearchPath = searchPath
        loader?.close()
    }

    void 'a BeanInfo of the #owner that only a later context class loader sees is found'() {
        given:
        def thread = Thread.currentThread()
        def contextLoader = thread.contextClassLoader
        def loader = compileBeanInfoFixture()
        def type = loader.loadClass(typeName)
        def beanInfos = Files.createDirectory(fixtures.resolve('visible-to-context-only'))
        compileBeanInfo('beaninfos', beanInfos)
        def customLoader = new URLClassLoader([beanInfos.toUri().toURL()] as URL[], loader)

        when: 'the lookup is warm, without a BeanInfo in sight'
        def before = ClassPropertyFetcher.getStaticPropertyValue(type, 'scope', String)
        def untouched = ClassInfo.getClassInfo(type).metaClassForClass == null

        then:
        before == null
        untouched

        when:
        thread.contextClassLoader = customLoader

        then:
        ClassPropertyFetcher.getStaticPropertyValue(type, 'scope', String) == 'searched'
        ClassPropertyFetcher.getPropertyType(type, 'scope') == String

        cleanup:
        thread.contextClassLoader = contextLoader
        customLoader?.close()
        loader?.close()

        where:
        owner        | typeName
        'class'      | 'beaninfos.Fixture$Bean'
        'superclass' | 'beaninfos.Fixture$Child'
    }

    void 'a #failure.simpleName that a static getter #declares reaches the caller as it does from a metaclass'() {
        given:
        assert ClassInfo.getClassInfo(type).metaClassForClass == null

        when: 'read before there is a metaclass'
        ClassPropertyFetcher.getStaticPropertyValue(type, 'scope', String)

        then:
        def cold = thrown(failure)
        cold.message == 'read'

        when:
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(type, 'scope', String)

        then:
        def hierarchy = thrown(failure)
        hierarchy.message == 'read'
        ClassInfo.getClassInfo(type).metaClassForClass == null

        when: 'read with a metaclass'
        GroovySystem.metaClassRegistry.getMetaClass(type)
        ClassPropertyFetcher.getStaticPropertyValue(type, 'scope', String)

        then:
        def warm = thrown(failure)
        warm.message == 'read'

        where:
        type              | failure        | declares
        DeclaredFailure   | IOException    | 'declares'
        UndeclaredFailure | IOException    | 'does not declare'
        ErrorFailure      | AssertionError | 'does not declare'
    }

    void 'static properties are read below a superclass with a private method that needs an absent class'() {
        given: 'a class loader that does not have the optional dependency'
        def loader = compileFixture('''
            package optional;
            public class Fixture {
                public static class Dependency {}
                public static class Parent {
                    private Dependency convert(Dependency value) { return value; }
                }
                public static class Child extends Parent {
                    public static String constant = "field";
                    public static String getScope() { return "getter"; }
                }
            }
        ''')
        Files.delete(fixtures.resolve('optional/Fixture$Dependency.class'))
        def type = loader.loadClass('optional.Fixture$Child')
        def parent = loader.loadClass('optional.Fixture$Parent')
        def read = {
            [
                ClassPropertyFetcher.getStaticPropertyValue(type, 'scope', String),
                ClassPropertyFetcher.getStaticPropertyValue(type, 'constant', String),
                ClassPropertyFetcher.getStaticPropertyValue(type, 'missing', String),
                ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(type, 'scope', String),
                ClassPropertyFetcher.getPropertyType(type, 'scope'),
                ClassPropertyFetcher.getPropertyType(type, 'missing')
            ]
        }

        when: 'the types of the private method are resolved'
        parent.getDeclaredMethods()

        then: 'the optional dependency is missing'
        thrown(NoClassDefFoundError)

        when: 'the properties are read before and after Groovy creates the metaclass'
        assert ClassInfo.getClassInfo(type).metaClassForClass == null
        def cold = read()
        GroovySystem.metaClassRegistry.getMetaClass(type)
        def warm = read()

        then:
        cold == ['getter', 'field', null, ['getter'], String, null]
        warm == cold

        cleanup:
        loader?.close()
    }

    void 'there is no property without a name'() {
        expect:
        ClassPropertyFetcher.getStaticPropertyValue(NamelessProperties, name, Object) == null
        ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(NamelessProperties, name, Object) == []
        ClassPropertyFetcher.getPropertyType(NamelessProperties, name) == null
        ClassPropertyFetcher.forClass(FetchedProperties).getStaticPropertyValue(name, Object) == null

        where:
        name << [null, '']
    }

    private URLClassLoader compileFixture(String source) {
        def file = Files.writeString(fixtures.resolve('Fixture.java'), source)
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-proc:none', '-d', fixtures.toString(), file.toString()) == 0
        new URLClassLoader([fixtures.toUri().toURL()] as URL[], getClass().classLoader)
    }

    // A bean, and the BeanInfo that a class named after the bean has yet to extend to be found
    private URLClassLoader compileBeanInfoFixture() {
        compileFixture('''
            package beaninfos;
            import java.beans.*;
            public class Fixture extends SimpleBeanInfo {
                public static class Bean {
                    public static String readScope() { return "searched"; }
                    public Integer readLevel() { return 1; }
                }
                public static class Child extends Bean {}
                @Override public PropertyDescriptor[] getPropertyDescriptors() {
                    try {
                        return new PropertyDescriptor[] {
                            new PropertyDescriptor("scope", Bean.class.getMethod("readScope"), null),
                            new PropertyDescriptor("level", Bean.class.getMethod("readLevel"), null)
                        };
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        ''')
    }

    private void compileBeanInfo(String packageName, Path target) {
        def file = Files.writeString(fixtures.resolve('Fixture$BeanBeanInfo.java'),
                "package $packageName; public class Fixture\$BeanBeanInfo extends beaninfos.Fixture {}")
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-proc:none', '-cp', fixtures.toString(),
                '-d', target.toString(), file.toString()) == 0
    }

    static class Described {
        static String readScope() { 'described' }
    }

    // Static, since dynamic code would need the metaclass that is being created
    @CompileStatic
    static class DescribedBeanInfo extends SimpleBeanInfo {
        @Override
        PropertyDescriptor[] getPropertyDescriptors() {
            [new PropertyDescriptor('scope', Described.getMethod('readScope'), null)] as PropertyDescriptor[]
        }
    }

    static class DescribedChild extends Described {}

    static class Redescribed {
        static String getScope() { 'getter' }
        static String readScope() { 'described' }
    }

    @CompileStatic
    static class RedescribedBeanInfo extends SimpleBeanInfo {
        @Override
        PropertyDescriptor[] getPropertyDescriptors() {
            [new PropertyDescriptor('scope', Redescribed.getMethod('readScope'), null)] as PropertyDescriptor[]
        }
    }

    static class DeclaredFailure {
        static String getScope() throws IOException { throw new IOException('read') }
    }

    static class UndeclaredFailure {
        static String getScope() { throw new IOException('read') }
    }

    static class ErrorFailure {
        static String getScope() { throw new AssertionError((Object) 'read') }
    }

    static class NamelessProperties {
        static String scope = 'scope'
    }

    static class MissingParent implements MissingContract {}

    static class MissingChild extends MissingParent {
        String instance
        static String present = 'present'
    }

    interface MissingContract {}

    interface FetchedContract {}

    static class FetchedProperties implements FetchedContract {
        static String scope = 'scope'
    }

    interface TypedContract {
        String constant = 'constant'
    }

    static class TypedProperties implements TypedContract {
        private static String internal = 'internal'
        public final Long fixed = 1L
        Integer instance
        BigDecimal getComputed() { 1.0 }
        boolean isActive() { true }
        void setWriteOnly(String value) {}
        URL getURL() { null }
        String getlower() { 'lower' }
    }

    static class TypedChild extends TypedProperties {}

    static class LateProperties {}

    static class LateParent {}

    static class LateChild extends LateParent {}

    interface LateContract {}

    static class LateImplementor implements LateContract {}

    interface LateParentContract {}

    static class LateImplementorParent implements LateParentContract {}

    static class LateImplementorChild extends LateImplementorParent {}

    static class ExpandoParent {
        static String getScope() { 'original' }
    }

    static class ExpandoChild extends ExpandoParent {}

    static class HandledProperties {}

    @CompileStatic
    static class AddingCreationHandle extends MetaClassRegistry.MetaClassCreationHandle {
        @Override
        protected MetaClass createNormalMetaClass(Class theClass, MetaClassRegistry registry) {
            if (theClass !== HandledProperties) {
                return new MetaClassImpl(registry, theClass)
            }
            new ConventionPropertiesMetaClass(new MetaClassImpl(registry, theClass))
        }
    }

    static class ConventionSource {
        static String getScope() { 'convention' }
    }

    static class ExtendedChild extends ExtendedProperties {}

    interface VisibleContract {
        String constant = 'constant'
    }

    static class VisibleParent implements VisibleContract {
        private static String privateField = 'private'
        protected static String guardedField = 'protected'
        @PackageScope static String packageField = 'package'
        protected static String getGuardedGetter() { 'protected getter' }
        static String getlower() { 'lower case accessor' }
    }

    static class VisibleChild extends VisibleParent {}

    static class TraitProperties implements StaticTrait {}

    static class TraitChild extends TraitProperties {}

    static class HierarchyBase {
        public static String open = 'open'
        static String property = 'base'
        static String getGetter() { 'getter' }
    }

    static class HierarchyInherits extends HierarchyBase {}

    static class HierarchyMissing extends HierarchyBase {}

    static class HierarchyGap extends HierarchyBase {}

    static class HierarchyOpen extends HierarchyBase {}

    static class HierarchyOwn extends HierarchyBase {
        static String property = 'own'
    }

    interface HierarchyContract {
        String property = 'constant'
    }

    static class HierarchyConstant extends HierarchyBase implements HierarchyContract {}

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

trait StaticTrait {

    static String fromTrait = 'trait'
}

class ConventionProperties {}

class ExtendedProperties {}

class StaticPropertyExtension {

    static String getExtended(ExtendedProperties self) {
        'static extension'
    }
}

class InstancePropertyExtension {

    static Integer getExtendedInstance(ExtendedProperties self) {
        1
    }
}
