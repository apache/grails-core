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
package eventlisteners

import java.lang.annotation.ElementType
import java.lang.annotation.Repeatable
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target

import org.aopalliance.intercept.MethodInterceptor
import org.aopalliance.intercept.MethodInvocation

import org.springframework.beans.factory.BeanNameAware
import org.springframework.beans.factory.FactoryBean
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.AliasFor
import org.springframework.transaction.event.TransactionalEventListener

/** The event the listeners of the corpus listen to. */
class Ping {
}

/** What the listeners did, and which of the beans counted were created. */
class Calls {

    static final List<String> RECORDED = Collections.synchronizedList(new ArrayList<String>())
    static final List<String> CREATED = Collections.synchronizedList(new ArrayList<String>())
    static final List<String> ASKED = Collections.synchronizedList(new ArrayList<String>())

    static void record(String beanName, String method) {
        RECORDED.add(beanName + '.' + method)
    }

    static void reset() {
        RECORDED.clear()
        CREATED.clear()
        ASKED.clear()
    }
}

abstract class Recording implements BeanNameAware {

    String beanName

    @Override
    void setBeanName(String name) {
        beanName = name
    }

    protected void record(String method) {
        Calls.record(beanName, method)
    }
}

class DirectListener extends Recording {

    @EventListener
    void onPing(Ping ping) {
        record('onPing')
    }
}

/** A bean with methods but no listener, which the pre-check skips. */
class QuietBean extends Recording {

    void handle(Ping ping) {
        record('handle')
    }

    String describe() {
        'quiet'
    }
}

interface PingHandler {

    @EventListener
    void onPingFromInterface(Ping ping)
}

class InterfaceListener extends Recording implements PingHandler {

    @Override
    void onPingFromInterface(Ping ping) {
        record('onPingFromInterface')
    }
}

class DefaultMethodListener extends Recording implements DefaultMethodListening {
}

abstract class ListeningBase extends Recording {

    @EventListener
    void onPingFromSuperclass(Ping ping) {
        record('onPingFromSuperclass')
    }
}

class SuperclassListener extends ListeningBase {
}

class OverridingListener extends ListeningBase {

    @Override
    void onPingFromSuperclass(Ping ping) {
        record('overridingOnPingFromSuperclass')
    }
}

trait PingListening {

    abstract String getBeanName()

    @EventListener
    void onPingFromTrait(Ping ping) {
        Calls.record(getBeanName(), 'onPingFromTrait')
    }
}

class TraitListener extends Recording implements PingListening {
}

@Retention(RetentionPolicy.RUNTIME)
@Target([ElementType.METHOD, ElementType.ANNOTATION_TYPE])
@EventListener
@interface OnPing {

    @AliasFor(annotation = EventListener, attribute = 'classes')
    Class<?>[] value() default []
}

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@OnPing(Ping)
@interface WhenPinged {
}

class ComposedListener extends Recording {

    @OnPing(Ping)
    void whenPinged() {
        record('whenPinged')
    }
}

class DeepComposedListener extends Recording {

    @WhenPinged
    void whenPingedDeeply() {
        record('whenPingedDeeply')
    }
}

class TransactionalListener extends Recording {

    @TransactionalEventListener(fallbackExecution = true)
    void afterCommit(Ping ping) {
        record('afterCommit')
    }
}

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@EventListener
@Repeatable(OnPingsRepeated)
@interface OnPingRepeatable {
}

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@interface OnPingsRepeated {

    OnPingRepeatable[] value()
}

/**
 * A listener annotation once, and twice, which puts only their container on the method: a container that is not
 * itself meta-annotated with {@code @EventListener}.
 */
class RepeatedListener extends Recording {

    @OnPingRepeatable
    void once(Ping ping) {
        record('once')
    }

    @OnPingRepeatable
    @OnPingRepeatable
    void twice(Ping ping) {
        record('twice')
    }
}

class StaticListener {

    @EventListener
    static void onPingStatically(Ping ping) {
        Calls.record('staticListener', 'onPingStatically')
    }
}

class PrivateListener extends Recording {

    @EventListener
    private void onPingPrivately(Ping ping) {
        record('onPingPrivately')
    }
}

class ListenerSwitch {

    boolean on = true
}

class ConditionalListener extends Recording {

    @EventListener(condition = '@listenerSwitch.on')
    void onPingWhenOn(Ping ping) {
        record('onPingWhenOn')
    }

    @EventListener(condition = '!@listenerSwitch.on')
    void onPingWhenOff(Ping ping) {
        record('onPingWhenOff')
    }
}

class ScopedListener extends Recording {

    @EventListener
    void onPingFromScope(Ping ping) {
        record('onPingFromScope')
    }
}

class PrototypeListener extends Recording {

    PrototypeListener() {
        Calls.CREATED.add('prototypeListener')
    }

    @EventListener
    void onPingFromPrototype(Ping ping) {
        record('onPingFromPrototype')
    }
}

class LazyListener extends Recording {

    LazyListener() {
        Calls.CREATED.add('lazyListener')
    }

    @EventListener
    void onPingLazily(Ping ping) {
        record('onPingLazily')
    }
}

class Product extends Recording {

    @EventListener
    void onPingFromProduct(Ping ping) {
        record('onPingFromProduct')
    }
}

/** Spring registers the listeners of the object a factory bean makes, not those of the factory. */
class ProductFactoryBean implements FactoryBean<Product> {

    @Override
    Product getObject() {
        new Product(beanName: 'product')
    }

    @Override
    Class<?> getObjectType() {
        Product
    }

    @EventListener
    void onPingFromFactory(Ping ping) {
        Calls.record('productFactory', 'onPingFromFactory')
    }
}

class CountingInterceptor implements MethodInterceptor {

    int count

    @Override
    Object invoke(MethodInvocation invocation) throws Throwable {
        count++
        invocation.proceed()
    }
}

/** Proxied with a JDK proxy of {@link PingHandler}. */
class ProxiedInterfaceListener extends Recording implements PingHandler {

    @Override
    void onPingFromInterface(Ping ping) {
        record('onPingFromInterface')
    }
}

/** Proxied with a subclass. */
class ProxiedClassListener extends Recording {

    @EventListener
    void onPingThroughProxy(Ping ping) {
        record('onPingThroughProxy')
    }
}

/** A class the application registers as a Grails controller. */
class ListeningController extends Recording {

    ListeningController() {
        Calls.CREATED.add('listeningController')
    }

    @EventListener
    void onPingInController(Ping ping) {
        record('onPingInController')
    }

    def index() {
        [:]
    }
}

/** A controller without a listener. */
class QuietController {

    def index() {
        [:]
    }
}

/** A class the application registers as a Grails service. */
class ListeningService extends Recording {

    @EventListener
    void onPingInService(Ping ping) {
        record('onPingInService')
    }
}

/** A Spring MVC controller, which is no Grails artefact. */
@org.springframework.stereotype.Controller
class SpringAnnotatedController extends Recording {

    @EventListener
    void onPingInSpringController(Ping ping) {
        record('onPingInSpringController')
    }
}

/** A class whose methods name {@link MissingType}, which the class loader it is loaded from cannot load. */
class ListenerNamingMissingType {

    @EventListener
    void onPing(Ping ping) {
        Calls.record('listenerNamingMissingType', 'onPing')
    }

    void take(MissingType missing) {
    }
}

class MissingType {
}

/** Loads {@link ListenerNamingMissingType} itself, and cannot load {@link MissingType}. */
class HidingClassLoader extends ClassLoader {

    HidingClassLoader(ClassLoader parent) {
        super(parent)
    }

    static Class<?> listenerNamingMissingType() {
        new HidingClassLoader(ListenerNamingMissingType.classLoader).loadClass(ListenerNamingMissingType.name)
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            if (name == MissingType.name) {
                throw new ClassNotFoundException(name)
            }
            if (name == ListenerNamingMissingType.name) {
                Class<?> loaded = findLoadedClass(name)
                if (loaded == null) {
                    byte[] bytes = getParent().getResourceAsStream(name.replace('.', '/') + '.class').bytes
                    loaded = defineClass(name, bytes, 0, bytes.length)
                }
                return loaded
            }
            super.loadClass(name, resolve)
        }
    }
}
