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

package org.grails.datastore.gorm.plugin.support

import groovy.transform.CompileStatic

import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory

import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.SimpleBeanDefinitionRegistry

import grails.spring.BeanBuilder

/**
 * Registers bean definitions written in the bean builder DSL, such as the closure a datastore's
 * Spring initializer returns from {@code getBeanDefinitions}, from a plugin's {@code beanRegistrar()}.
 *
 * <p>The definitions are the ones the bean builder produces, so a factory method, autowiring, an
 * alias and anything else {@code BeanRegistry.registerBean} cannot express is registered as the DSL
 * describes it.</p>
 *
 * <p>A plugin's registrar runs after the beans of every plugin's {@code doWithSpring} have been
 * registered, and after the registrars of the plugins that load before it. A name the registry already
 * has is therefore a bean another plugin or the application chose to provide, and it is kept: the
 * definition described under that name is left out, and so is an alias that would hide it. Registering
 * over it would replace the bean chosen for the application with the general one, and a context that
 * does not allow bean definition overriding would refuse to start.</p>
 */
@CompileStatic
final class BeanDefinitionsSupport {

    private static final Log LOG = LogFactory.getLog(BeanDefinitionsSupport)

    private BeanDefinitionsSupport() {
    }

    /**
     * Registers the definitions and aliases the closure describes under the names the registry does
     * not already use.
     *
     * @param registry the registry of the application context
     * @param beanDefinitions the bean definitions, in the bean builder DSL
     * @param classLoader the class loader of the application, which the bean builder loads classes with
     */
    static void registerMissing(BeanDefinitionRegistry registry, Closure<?> beanDefinitions, ClassLoader classLoader) {
        BeanBuilder beanBuilder = new BeanBuilder(null, null, classLoader)
        beanBuilder.beans(beanDefinitions)
        SimpleBeanDefinitionRegistry described = new SimpleBeanDefinitionRegistry()
        beanBuilder.registerBeans(described)

        String[] beanNames = described.beanDefinitionNames
        for (String beanName : beanNames) {
            if (registry.isBeanNameInUse(beanName)) {
                LOG.debug("Keeping the bean [${beanName}] the context already has")
                continue
            }
            registry.registerBeanDefinition(beanName, described.getBeanDefinition(beanName))
        }
        for (String beanName : beanNames) {
            for (String alias : described.getAliases(beanName)) {
                if (registry.isBeanNameInUse(alias)) {
                    LOG.debug("Keeping the bean [${alias}] the context already has, rather than making it an alias of [${beanName}]")
                    continue
                }
                registry.registerAlias(beanName, alias)
            }
        }
    }
}
