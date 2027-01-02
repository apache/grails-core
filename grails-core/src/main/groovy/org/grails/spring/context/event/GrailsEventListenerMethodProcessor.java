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
package org.grails.spring.context.event;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedObject;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.event.EventListener;
import org.springframework.context.event.EventListenerMethodProcessor;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import grails.boot.config.EventListenerBeanFilter;
import grails.config.Settings;
import grails.core.ArtefactHandler;
import grails.core.GrailsApplication;
import grails.core.GrailsClass;
import grails.util.MethodAnnotationCandidates;
import org.apache.grails.common.aot.AheadOfTimeProcessing;

/**
 * Spring's {@link EventListenerMethodProcessor}, which looks for the {@code @EventListener} methods only of the
 * beans whose class can have one, and leaves out the beans of the artefact types
 * {@link Settings#SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES} lists and those an {@link EventListenerBeanFilter}
 * excludes. It takes the place of Spring's under Spring's bean name when an application turns on
 * {@link Settings#SPRING_EVENT_LISTENERS_PRE_CHECK} (see {@link #replaceDefaultProcessor}).
 *
 * <p>Spring's processor walks the names of all beans, resolves the class of each, the target class of a proxy, and
 * searches every method of it, and of its superclasses and interfaces, for the annotation. This one hands Spring's
 * processor the same names less those of the beans whose class no such search can find a listener on, because no
 * method declared in its hierarchy carries the annotation or one meta-annotated with it (see
 * {@link MethodAnnotationCandidates}), and less the excluded ones. Spring's processor then does what it always does
 * for the rest: it is not copied, only given fewer names. The class of a bean is resolved as Spring's processor
 * resolves it; a bean whose class cannot be resolved is left out, as Spring's processor leaves it out.</p>
 *
 * <p>The names reach Spring's processor through the bean factory it is given, which answers every call as the bean
 * factory of the context does except the one for the names of all beans, while this processor looks for the
 * listeners. An excluded bean whose class declares listener methods is reported with a warning naming them.</p>
 *
 * @since 10.0
 */
public class GrailsEventListenerMethodProcessor extends EventListenerMethodProcessor {

    /**
     * The artefact types whose listeners are left out when {@link Settings#SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES}
     * is not set.
     */
    public static final List<String> DEFAULT_EXCLUDED_ARTEFACT_TYPES = List.of("Controller");

    private static final Logger LOG = LoggerFactory.getLogger(GrailsEventListenerMethodProcessor.class);

    private static final Method GET_BEAN_NAMES_FOR_TYPE;

    static {
        try {
            GET_BEAN_NAMES_FOR_TYPE = ListableBeanFactory.class.getMethod("getBeanNamesForType", Class.class);
        }
        catch (NoSuchMethodException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private ConfigurableListableBeanFactory beanFactory;

    private ApplicationContext applicationContext;

    private volatile Search search;

    /**
     * Whether the given environment turns on {@link Settings#SPRING_EVENT_LISTENERS_PRE_CHECK}, and the application
     * can have it: it is not being processed ahead of time, does not run on what that generated, and does not run in
     * a native image, where the bean definitions Spring's processor was registered with are code. When the setting is
     * on but the application cannot have it, a line at info level says so.
     *
     * @param environment the environment of the application context
     * @return whether the processor replaces Spring's
     */
    public static boolean isEnabled(Environment environment) {
        if (!environment.getProperty(Settings.SPRING_EVENT_LISTENERS_PRE_CHECK, Boolean.class, false)) {
            return false;
        }
        String aheadOfTime = AheadOfTimeProcessing.describeAheadOfTimeStart();
        if (aheadOfTime != null) {
            LOG.info("{} is on, but Spring's own processor looks for the @EventListener methods of every bean and " +
                    "registers them all, those of the artefact types {} lists included: {}",
                    Settings.SPRING_EVENT_LISTENERS_PRE_CHECK, Settings.SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES,
                    aheadOfTime);
            return false;
        }
        return true;
    }

    /**
     * Makes the bean Spring registers under {@link AnnotationConfigUtils#EVENT_LISTENER_PROCESSOR_BEAN_NAME} an
     * instance of this class, when the environment turns on {@link Settings#SPRING_EVENT_LISTENERS_PRE_CHECK}. Only
     * the class of the definition Spring registered is changed: its role, its source, its attributes, and its place
     * among the definitions, and so the order in which its listeners are registered relative to the work of the
     * other beans Spring calls once the singletons are created, stay as they were.
     *
     * <p>A definition the application or a library put in place of Spring's, one that is created by a supplier or a
     * factory method, and a processor that already exists, are left as they are.</p>
     *
     * @param beanFactory the bean factory of the application context, before its post-processors are created
     * @param environment the environment of the application context
     * @return whether the processor was replaced
     */
    public static boolean replaceDefaultProcessor(ConfigurableListableBeanFactory beanFactory, Environment environment) {
        if (!isEnabled(environment)) {
            return false;
        }
        String beanName = AnnotationConfigUtils.EVENT_LISTENER_PROCESSOR_BEAN_NAME;
        if (!beanFactory.containsBeanDefinition(beanName)) {
            LOG.debug("The context registers no event listener processor, so none is replaced");
            return false;
        }
        if (beanFactory.containsSingleton(beanName)) {
            LOG.debug("The event listener processor of the context already exists, so it is kept");
            return false;
        }
        BeanDefinition definition = beanFactory.getBeanDefinition(beanName);
        if (!(definition instanceof AbstractBeanDefinition abstractDefinition) || !isSpringDefinition(abstractDefinition)) {
            LOG.debug("The event listener processor of the context is not the one Spring registers, so it is kept: {}",
                    definition);
            return false;
        }
        abstractDefinition.setBeanClass(GrailsEventListenerMethodProcessor.class);
        // the definition may already have been merged, with Spring's class, while the post-processors were looked up
        beanFactory.clearMetadataCache();
        return true;
    }

    private static boolean isSpringDefinition(AbstractBeanDefinition definition) {
        return EventListenerMethodProcessor.class.getName().equals(definition.getBeanClassName()) &&
                definition.getInstanceSupplier() == null &&
                definition.getFactoryBeanName() == null &&
                definition.getFactoryMethodName() == null &&
                definition.getParentName() == null;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) {
        super.setApplicationContext(applicationContext);
        this.applicationContext = applicationContext;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        this.beanFactory = beanFactory;
        super.postProcessBeanFactory(searchView(beanFactory));
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (beanFactory == null || applicationContext == null) {
            super.afterSingletonsInstantiated();
            return;
        }
        Search current = new Search(beanFactory, applicationContext.getEnvironment());
        search = current;
        try {
            super.afterSingletonsInstantiated();
        }
        finally {
            search = null;
            current.report();
        }
    }

    /**
     * The bean factory Spring's processor is given: the given one, except that, while this processor looks for the
     * listeners, the names of all beans are those {@link Search#searchedBeanNames} keeps.
     */
    private ConfigurableListableBeanFactory searchView(ConfigurableListableBeanFactory target) {
        InvocationHandler handler = (proxy, method, args) -> {
            Search current = search;
            if (current != null && current.thread == Thread.currentThread() &&
                    GET_BEAN_NAMES_FOR_TYPE.equals(method) && args[0] == Object.class) {
                return current.searchedBeanNames(target.getBeanNamesForType(Object.class));
            }
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "Bean factory searched for @EventListener methods: " + target;
                    default -> method.invoke(target, args);
                };
            }
            try {
                return method.invoke(target, args);
            }
            catch (InvocationTargetException ex) {
                throw ex.getTargetException();
            }
        };
        return (ConfigurableListableBeanFactory) Proxy.newProxyInstance(ConfigurableListableBeanFactory.class.getClassLoader(),
                new Class<?>[] { ConfigurableListableBeanFactory.class }, handler);
    }

    /**
     * The artefact types the environment lists in {@link Settings#SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES},
     * as a list or a comma-separated value, or {@link #DEFAULT_EXCLUDED_ARTEFACT_TYPES} when it does not set it.
     */
    static Set<String> excludedArtefactTypes(Environment environment) {
        String key = Settings.SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES;
        // adapted rather than validated: the setting is not in Spring Boot's canonical form, and the binder matches it
        // in the forms an application writes it, such as a list in YAML or indexed properties
        BindResult<List<String>> bound = Binder.get(environment).bind(ConfigurationPropertyName.adapt(key, '.'),
                Bindable.listOf(String.class));
        Collection<String> types;
        if (bound.isBound()) {
            types = bound.get();
        }
        else if (environment.containsProperty(key)) {
            types = StringUtils.commaDelimitedListToSet(environment.getProperty(key, ""));
        }
        else {
            types = DEFAULT_EXCLUDED_ARTEFACT_TYPES;
        }
        Set<String> trimmed = new LinkedHashSet<>();
        for (String type : types) {
            if (StringUtils.hasText(type)) {
                trimmed.add(type.trim());
            }
        }
        return trimmed;
    }

    /**
     * One search for the listeners, while the singletons of the context are being completed.
     */
    private static final class Search {

        final Thread thread = Thread.currentThread();

        final ConfigurableListableBeanFactory beanFactory;

        final MethodAnnotationCandidates candidates = new MethodAnnotationCandidates(EventListener.class);

        /** The classes of the artefacts whose listeners are left out, with their artefact type. */
        final Map<Class<?>, String> excludedArtefacts;

        final List<EventListenerBeanFilter> filters;

        final Set<Class<?>> warned = new HashSet<>();

        int beans;

        int withoutListeners;

        int excluded;

        Search(ConfigurableListableBeanFactory beanFactory, Environment environment) {
            this.beanFactory = beanFactory;
            this.excludedArtefacts = excludedArtefacts(beanFactory, excludedArtefactTypes(environment));
            this.filters = beanFactory.getBeanProvider(EventListenerBeanFilter.class).orderedStream().toList();
        }

        /**
         * The given names less those of the beans no listener can be found on, and of those excluded.
         */
        String[] searchedBeanNames(String[] beanNames) {
            List<String> searched = new ArrayList<>(beanNames.length);
            for (String beanName : beanNames) {
                beans++;
                if (isSearched(beanName)) {
                    searched.add(beanName);
                }
            }
            return searched.toArray(new String[0]);
        }

        private boolean isSearched(String beanName) {
            if (ScopedProxyUtils.isScopedTarget(beanName)) {
                // Spring's processor leaves the target of a scoped proxy to the proxy
                return true;
            }
            Class<?> type = targetClass(beanName);
            if (type == null) {
                return false;
            }
            if (!candidates.isCandidateClass(type)) {
                withoutListeners++;
                return false;
            }
            String exclusion = exclusion(beanName, ClassUtils.getUserClass(type));
            if (exclusion != null) {
                excluded++;
                warnOfListeners(beanName, type, exclusion);
                return false;
            }
            return true;
        }

        /**
         * The class Spring's processor searches for the bean of the given name: the class of the bean, or of the
         * object a proxy stands for, and for a scoped proxy the class of its target. {@code null} when the class
         * cannot be resolved, which Spring's processor ignores too.
         */
        private Class<?> targetClass(String beanName) {
            Class<?> type;
            try {
                type = AutoProxyUtils.determineTargetClass(beanFactory, beanName);
            }
            catch (Throwable ex) {
                LOG.debug("Could not resolve target class for bean with name '{}'", beanName, ex);
                return null;
            }
            if (type != null && ScopedObject.class.isAssignableFrom(type)) {
                try {
                    Class<?> targetClass = AutoProxyUtils.determineTargetClass(beanFactory,
                            ScopedProxyUtils.getTargetBeanName(beanName));
                    if (targetClass != null) {
                        type = targetClass;
                    }
                }
                catch (Throwable ex) {
                    LOG.debug("Could not resolve target bean for scoped proxy '{}'", beanName, ex);
                }
            }
            return type;
        }

        /**
         * Why the listeners of the bean are left out, or {@code null} when they are not.
         */
        private String exclusion(String beanName, Class<?> beanClass) {
            String artefactType = excludedArtefacts.get(beanClass);
            boolean included = artefactType == null;
            String exclusion = included ? null : "it is a Grails " + artefactType + " artefact, and " +
                    Settings.SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES + " lists " + artefactType +
                    ". Handle these events in a service or another bean, or remove " + artefactType + " from " +
                    Settings.SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES + " to register them.";
            for (EventListenerBeanFilter filter : filters) {
                boolean decision;
                try {
                    decision = filter.include(beanName, beanClass, included);
                }
                catch (RuntimeException | LinkageError ex) {
                    throw new BeanInitializationException("Failed to decide whether to register the @EventListener " +
                            "methods of bean with name '" + beanName + "' with " + ClassUtils.getUserClass(filter).getName() +
                            ": " + ex.getMessage(), ex);
                }
                if (decision != included) {
                    included = decision;
                    exclusion = included ? null : "the " + EventListenerBeanFilter.class.getSimpleName() + " " +
                            ClassUtils.getUserClass(filter).getName() + " excludes it.";
                }
            }
            return exclusion;
        }

        /**
         * Warns, once for each class, of the listener methods of an excluded bean, which Spring would have registered:
         * those Spring's own search finds on a class Spring's processor searches.
         */
        private void warnOfListeners(String beanName, Class<?> type, String exclusion) {
            if (!warned.add(type) || !AnnotationUtils.isCandidateClass(type, EventListener.class) ||
                    isSpringContainerClass(type)) {
                return;
            }
            Set<Method> methods;
            try {
                methods = MethodIntrospector.selectMethods(type, (MethodIntrospector.MetadataLookup<EventListener>) method ->
                        AnnotatedElementUtils.findMergedAnnotation(method, EventListener.class)).keySet();
            }
            catch (Throwable ex) {
                LOG.debug("Could not resolve methods for bean with name '{}'", beanName, ex);
                return;
            }
            if (methods.isEmpty()) {
                return;
            }
            String names = methods.stream().map(Search::describe).sorted().collect(Collectors.joining(", "));
            LOG.warn("The @EventListener methods {} of bean '{}' are not registered: {}", names, beanName, exclusion);
        }

        void report() {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Left {} of {} beans to Spring's search for @EventListener methods: the classes of {} declare " +
                        "none, and {} were excluded", beans - withoutListeners - excluded, beans, withoutListeners, excluded);
            }
        }

        private static String describe(Method method) {
            String parameters = Arrays.stream(method.getParameterTypes()).map(Class::getSimpleName)
                    .collect(Collectors.joining(", "));
            return ClassUtils.getUserClass(method.getDeclaringClass()).getName() + "." + method.getName() +
                    "(" + parameters + ")";
        }

        /**
         * Spring's processor does not search the classes of Spring itself that are not components.
         */
        private static boolean isSpringContainerClass(Class<?> type) {
            return type.getName().startsWith("org.springframework.") &&
                    !AnnotatedElementUtils.isAnnotated(ClassUtils.getUserClass(type), Component.class);
        }

        private static Map<Class<?>, String> excludedArtefacts(ConfigurableListableBeanFactory beanFactory,
                Set<String> artefactTypes) {
            Map<Class<?>, String> artefacts = new HashMap<>();
            if (artefactTypes.isEmpty() || !beanFactory.containsLocalBean(GrailsApplication.APPLICATION_ID)) {
                return artefacts;
            }
            Object bean = beanFactory.getBean(GrailsApplication.APPLICATION_ID);
            if (!(bean instanceof GrailsApplication grailsApplication)) {
                return artefacts;
            }
            for (String artefactType : artefactTypes) {
                ArtefactHandler handler = handler(grailsApplication, artefactType);
                if (handler == null) {
                    LOG.debug("{} lists {}, which is not an artefact type of the application",
                            Settings.SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES, artefactType);
                    continue;
                }
                for (GrailsClass artefact : grailsApplication.getArtefacts(handler.getType())) {
                    artefacts.put(artefact.getClazz(), handler.getType());
                }
            }
            return artefacts;
        }

        /**
         * The handler of the artefact type of the given name, whatever its case.
         */
        private static ArtefactHandler handler(GrailsApplication grailsApplication, String artefactType) {
            for (ArtefactHandler handler : grailsApplication.getArtefactHandlers()) {
                if (handler.getType().toLowerCase(Locale.ROOT).equals(artefactType.toLowerCase(Locale.ROOT))) {
                    return handler;
                }
            }
            return null;
        }
    }
}
