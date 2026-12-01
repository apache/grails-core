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
package grails.gorm.tests.inheritance

import org.hibernate.Hibernate
import org.hibernate.proxy.HibernateProxy

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

/**
 * A to-one association typed as the root of a hierarchy is loaded as a proxy of the root class. Dynamic
 * Groovy code must be able to call what the subclass of the entity declares, implements or overrides through
 * that proxy, before and after the proxy is initialized, as it can through the entity. As for any Groovy
 * object, a metaclass given to the proxy, and a method added through its {@code metaClass} property, belong
 * to that proxy only.
 */
class InitializedSubclassProxySpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(Shape, Circle, Drawing, Site, Depot)
    }

    void "a method only the subclass implements is callable through an initialized proxy of the superclass"() {
        given:
        final shape = loadShapeProxy()
        Hibernate.initialize(shape)

        expect:
        manager.session.mappingContext.proxyFactory.isProxy(shape)
        kindPropertyOf(shape) == 'circle'
        kindOf(shape) == 'circle'
    }

    void "a method the subclass overrides is callable through an initialized proxy of the superclass"() {
        given:
        final shape = loadShapeProxy()
        Hibernate.initialize(shape)

        expect:
        manager.session.mappingContext.proxyFactory.isProxy(shape)
        descriptionOf(shape) == 'a circle named round'
    }

    void "a subclass method stays callable after the call that initializes the proxy"() {
        given:
        final shape = loadShapeProxy()

        expect: 'the first call initializes the proxy, the second goes through the initialized proxy'
        !Hibernate.isInitialized(shape)
        kindOf(shape) == 'circle'
        Hibernate.isInitialized(shape)
        kindOf(shape) == 'circle'
    }

    void "what only the subclass declares is reachable through an initialized proxy of the superclass"() {
        given:
        final shape = loadShapeProxy()
        Hibernate.initialize(shape)

        when:
        setRadius(shape, 5)

        then:
        radiusOf(shape) == 5
        radiusFieldOf(shape) == 5
        radiusDescriptionOf(shape) == 'a radius of 5'
        hasRadius(shape)
        respondsToRadiusDescription(shape)
    }

    void "a property a trait of the subclass declares is readable through an initialized proxy, at a call site that read an instance of the subclass first"() {
        given:
        new Depot(code: 'loaded').tap { id = 'loaded' }.save(failOnError: true)
        new Depot(code: 'proxied').tap { id = 'proxied' }.save(failOnError: true)
        manager.session.flush()
        manager.session.clear()
        final loaded = Depot.get('loaded')
        final proxied = Site.load('proxied')
        Hibernate.initialize(proxied)

        expect: 'the call site of codeOf() reads the loaded instance first'
        manager.session.mappingContext.proxyFactory.isProxy(proxied)
        codeOf(loaded) == 'loaded'
        codeOf(proxied) == 'proxied'
        siteIdOf(loaded) == 'loaded'
        siteIdOf(proxied) == 'proxied'
    }

    void "a method added to the metaclass of the subclass is callable through an initialized proxy of the superclass"() {
        given:
        Circle.metaClass.extra = { -> "extra of ${delegate.name}" }
        Circle.metaClass.describe = { -> "described through the metaclass of ${delegate.name}" }
        final shape = loadShapeProxy()
        Hibernate.initialize(shape)

        expect:
        extraOf(shape) == 'extra of round'
        descriptionOf(shape) == 'described through the metaclass of round'

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(Circle)
    }

    void "an initialized proxy still answers getClass(), equals(), hashCode(), is() and tap() as itself"() {
        given:
        final shape = loadShapeProxy()
        Hibernate.initialize(shape)
        final entity = Hibernate.unproxy(shape)

        expect:
        HibernateProxy.isAssignableFrom(classOf(shape))
        isEqual(shape, shape)
        !isEqual(shape, entity)
        hashCodeOf(shape) == System.identityHashCode(shape)
        isSame(shape, shape)
        !isSame(shape, entity)
        isSame(tapped(shape), shape)
    }

    void "a #persistentClass.simpleName proxy has the metaclass of its persistent class until it is initialized, and then that of its entity"() {
        given:
        final id = new Circle(name: 'round', radius: 3).save(failOnError: true).id
        manager.session.flush()
        manager.session.clear()
        final shape = persistentClass.load(id)

        expect:
        !Hibernate.isInitialized(shape)
        shape.getMetaClass().theClass == persistentClass
        metaClassTypeOf(shape) == persistentClass
        metaClassPropertyTypeOf(shape) == persistentClass
        !Hibernate.isInitialized(shape)

        when:
        Hibernate.initialize(shape)

        then:
        Hibernate.isInitialized(shape)
        Hibernate.unproxy(shape) instanceof Circle
        shape.getMetaClass().theClass == Circle
        metaClassTypeOf(shape) == Circle
        metaClassPropertyTypeOf(shape) == Circle
        shape.name == 'round'
        kindOf(shape) == 'circle'
        descriptionOf(shape) == 'a circle named round'

        where:
        persistentClass << [Shape, Circle]
    }

    void "a method added through the metaClass property of #description proxy is added to that instance, which keeps what its class has"() {
        given: 'the persistent class has an expando metaclass, and the subclass a method added to its metaclass'
        Shape.metaClass.greet = { -> 'hello' }
        Circle.metaClass.extra = { -> "extra of ${delegate.name}" }
        final shapes = loadShapes(initialized, 'first', 'second')
        final first = shapes[0]
        final second = shapes[1]

        when: 'as with Hibernate\'s own proxies, adding the method loads the entity'
        addWave(first)

        then:
        Hibernate.isInitialized(first)
        waveOf(first) == 'wave'
        greetingOf(first) == 'hello'
        extraOf(first) == 'extra of first'
        radiusOf(first) == 3
        hasRadius(first)
        !respondsToWave(second)
        !respondsToWave(new Circle())
        greetingOf(second) == 'hello'

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(Shape)
        GroovySystem.metaClassRegistry.removeMetaClass(Circle)

        where:
        initialized << [false, true]
        description = initialized ? 'an initialized' : 'an uninitialized'
    }

    void "a metaclass given to #description proxy #assignment is given to that instance"() {
        given:
        final shapes = loadShapes(initialized, 'first', 'second')
        final first = shapes[0]
        final second = shapes[1]
        final own = new ExpandoMetaClass(Shape, false, true)
        own.initialize()

        when: 'as with Hibernate\'s own proxies, giving the metaclass loads the entity'
        giveMetaClass(first, own, throughProperty)
        addWave(first)

        then:
        Hibernate.isInitialized(first)
        own.respondsTo(first, 'wave')
        waveOf(first) == 'wave'
        !respondsToWave(second)
        descriptionOf(first) == 'a circle named first'

        where:
        initialized | throughProperty
        false       | false
        false       | true
        true        | false
        true        | true

        description = initialized ? 'an initialized' : 'an uninitialized'
        assignment = throughProperty ? 'through its metaClass property' : 'with setMetaClass'
    }

    void "a metaclass given to #description proxy reads and writes its properties, and takes invokeMethod()"() {
        given:
        final shapes = loadShapes(initialized, 'first', 'second')
        final first = shapes[0]
        final second = shapes[1]
        final own = new ExpandoMetaClass(Shape, false, true)
        own.getName = { -> 'named by the metaclass' }
        own.nickname = 'none'
        own.wave = { -> 'wave' }
        own.initialize()

        when:
        giveMetaClass(first, own, false)
        setNickname(first, 'nick')

        then:
        nameOf(first) == 'named by the metaclass'
        nicknameOf(first) == 'nick'
        waveThroughInvokeMethod(first) == 'wave'
        nameOf(second) == 'second'

        where:
        initialized << [false, true]
        description = initialized ? 'an initialized' : 'an uninitialized'
    }

    private Shape loadShapeProxy() {
        new Drawing(shape: new Circle(name: 'round', radius: 3).save(failOnError: true)).save(failOnError: true)
        manager.session.flush()
        manager.session.clear()
        Drawing.first().@shape
    }

    private List<Shape> loadShapes(boolean initialized, String... names) {
        final ids = names.collect { String name -> new Circle(name: name, radius: 3).save(failOnError: true).id }
        manager.session.flush()
        manager.session.clear()
        ids.collect { Long id ->
            final shape = Shape.load(id)
            if (initialized) {
                Hibernate.initialize(shape)
            }
            shape
        }
    }

    // Spock rewrites the calls in a condition, so the calls under test are made from ordinary methods

    private static Class metaClassTypeOf(Shape shape) {
        shape.metaClass.theClass
    }

    private static Class metaClassPropertyTypeOf(Shape shape) {
        shape.getProperty('metaClass').theClass
    }

    private static String kindPropertyOf(Shape shape) {
        shape.kind
    }

    private static String kindOf(Shape shape) {
        shape.getKind()
    }

    private static String descriptionOf(Shape shape) {
        shape.describe()
    }

    private static void setRadius(Shape shape, Integer radius) {
        shape.radius = radius
    }

    private static Integer radiusOf(Shape shape) {
        shape.radius
    }

    private static Integer radiusFieldOf(Shape shape) {
        shape.@radius
    }

    private static String radiusDescriptionOf(Shape shape) {
        shape.describeRadius()
    }

    private static boolean hasRadius(Shape shape) {
        shape.hasProperty('radius') != null
    }

    private static boolean respondsToRadiusDescription(Shape shape) {
        shape.respondsTo('describeRadius')
    }

    private static String codeOf(Site site) {
        site?.code
    }

    private static String siteIdOf(Site site) {
        site?.id
    }

    private static String extraOf(Shape shape) {
        shape.extra()
    }

    private static Class classOf(Shape shape) {
        shape.getClass()
    }

    private static boolean isEqual(Shape shape, Object other) {
        shape.equals(other)
    }

    private static int hashCodeOf(Shape shape) {
        shape.hashCode()
    }

    private static boolean isSame(Shape shape, Object other) {
        shape.is(other)
    }

    private static Shape tapped(Shape shape) {
        shape.tap { name = 'tapped' }
    }

    private static String nameOf(Shape shape) {
        shape.name
    }

    private static void setNickname(Shape shape, String nickname) {
        shape.nickname = nickname
    }

    private static String nicknameOf(Shape shape) {
        shape.nickname
    }

    private static Object waveThroughInvokeMethod(Shape shape) {
        shape.invokeMethod('wave', null)
    }

    private static void addWave(Shape shape) {
        shape.metaClass.wave = { -> 'wave' }
    }

    private static String waveOf(Shape shape) {
        shape.wave()
    }

    private static boolean respondsToWave(Shape shape) {
        shape.respondsTo('wave')
    }

    private static String greetingOf(Shape shape) {
        shape.greet()
    }

    private static void giveMetaClass(Shape shape, MetaClass metaClass, boolean throughProperty) {
        if (throughProperty) {
            shape.metaClass = metaClass
        } else {
            shape.setMetaClass(metaClass)
        }
    }
}

@Entity
abstract class Shape {

    String name

    static transients = ['kind']

    abstract String getKind()

    String describe() {
        "a shape named $name"
    }
}

@Entity
class Circle extends Shape {

    Integer radius

    @Override
    String getKind() {
        'circle'
    }

    @Override
    String describe() {
        "a circle named $name"
    }

    String describeRadius() {
        "a radius of $radius"
    }
}

@Entity
class Drawing {
    Shape shape
}

trait Coded {

    abstract String getId()

    abstract String getCode()
}

@Entity
abstract class Site {

    String id
    String code

    static mapping = {
        id generator: 'assigned'
    }
}

@Entity
class Depot extends Site implements Coded {
}
