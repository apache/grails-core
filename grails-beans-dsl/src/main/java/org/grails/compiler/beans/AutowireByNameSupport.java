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
package org.grails.compiler.beans;

import java.beans.PropertyDescriptor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapper;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.beans.factory.Aware;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.util.ClassUtils;

/**
 * Gives a bean the beans named after its properties, once its {@code @Bean} method has created it - what
 * the {@code beans} DSL's {@code .autowireByName()} qualifier compiles to, and what a bean builder
 * definition with {@code bean.autowire = 'byName'} gets from Spring.
 *
 * <p>The properties are those Spring autowires by name: each property with a setter whose type is not
 * a simple one (a primitive, a {@code String}, a number, a date, a class, an enum and the like) gets the
 * bean of its name, when there is one, and keeps its value otherwise. A property the construction names,
 * as {@code new MailStrategy(errorsStrategy: errors)} names {@code errorsStrategy}, keeps the value it
 * was given, as a property a bean builder definition sets does. A setter that an {@link Aware} interface
 * declares, through which Spring gives a bean its infrastructure, is left alone, and so is one a CGLIB
 * subclass declares. There is no dependency check: a property no bean is named after is not an error.</p>
 *
 * <p>The bean a property is given is recorded as a dependency of the bean being created, so it is
 * destroyed after it.</p>
 *
 * @since 10.0
 */
public final class AutowireByNameSupport {

    private AutowireByNameSupport() {
    }

    /**
     * Gives the bean the beans named after its properties.
     *
     * @param bean the bean its {@code @Bean} method created, or {@code null}
     * @param beanName the name of that bean, under which its dependencies are recorded
     * @param beanFactory the bean factory that holds the beans to give it
     * @param declaredProperties the properties the construction set, which keep their values
     * @return the bean
     */
    public static Object autowire(Object bean, String beanName, BeanFactory beanFactory, String[] declaredProperties) {
        if (bean == null) {
            return null;
        }
        BeanWrapperImpl wrapper = new BeanWrapperImpl(bean);
        ConfigurableBeanFactory configurable = beanFactory instanceof ConfigurableBeanFactory ?
                (ConfigurableBeanFactory) beanFactory : null;
        if (configurable != null) {
            // what the bean factory does with the wrapper of a bean it populates
            wrapper.setConversionService(configurable.getConversionService());
            configurable.copyRegisteredEditorsTo(wrapper);
        }
        Set<String> declared = declaredProperties == null ? Set.of() : new HashSet<>(Arrays.asList(declaredProperties));
        MutablePropertyValues values = new MutablePropertyValues();
        for (String propertyName : unsatisfiedNonSimpleProperties(wrapper, declared)) {
            if (beanFactory.containsBean(propertyName)) {
                values.add(propertyName, beanFactory.getBean(propertyName));
                if (configurable != null && beanName != null) {
                    configurable.registerDependentBean(propertyName, beanName);
                }
            }
        }
        if (!values.isEmpty()) {
            wrapper.setPropertyValues(values);
        }
        return bean;
    }

    /**
     * The properties Spring autowires by name, in the order it autowires them: by name.
     */
    private static SortedSet<String> unsatisfiedNonSimpleProperties(BeanWrapper wrapper, Set<String> declared) {
        SortedSet<String> result = new TreeSet<>();
        for (PropertyDescriptor descriptor : wrapper.getPropertyDescriptors()) {
            if (descriptor.getWriteMethod() != null && !declared.contains(descriptor.getName()) &&
                    !isExcluded(descriptor) && !BeanUtils.isSimpleProperty(descriptor.getPropertyType())) {
                result.add(descriptor.getName());
            }
        }
        return result;
    }

    private static boolean isExcluded(PropertyDescriptor descriptor) {
        Method setter = descriptor.getWriteMethod();
        Class<?> declaringClass = setter.getDeclaringClass();
        // A setter a CGLIB subclass declares is left alone unless its superclass declares it too
        if (declaringClass.getName().contains(ClassUtils.CGLIB_CLASS_SEPARATOR) &&
                !ClassUtils.hasMethod(declaringClass.getSuperclass(), setter)) {
            return true;
        }
        for (Class<?> implemented : ClassUtils.getAllInterfacesForClassAsSet(declaringClass)) {
            if (Aware.class.isAssignableFrom(implemented) && ClassUtils.hasMethod(implemented, setter)) {
                return true;
            }
        }
        return false;
    }

}
