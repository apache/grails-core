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
package org.grails.plugins;

import java.util.Arrays;
import java.util.Map;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import grails.plugins.ConditionalOnGrailsPlugin;
import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;
import grails.util.Environment;

/**
 * Matches when the Grails plugin named by {@link ConditionalOnGrailsPlugin} is loaded and enabled.
 *
 * <p>It asks the plugin manager the plugin lifecycle registers as a singleton of the context before
 * the configuration classes are read. The plugin manager has loaded no plugin that plugin discovery
 * left out, and the condition applies the test the lifecycle applies to a loaded plugin before it
 * registers the beans of its {@code doWithSpring} and {@code beanRegistrar()}: the plugin supports the
 * current environment and is enabled for the active profiles. Only this context's own plugin manager
 * counts, so the condition does not match in a context whose parent is the Grails application, where
 * the beans of the plugins are not registered either.</p>
 *
 * @since 10.0
 */
public class OnGrailsPluginCondition extends SpringBootCondition {

    private static final String NOT_LOADED = "no plugin of that name is loaded: it is not on the class path, it is " +
            "disabled, its environments leave out the current environment, it failed to load, or " +
            "grails.plugin.excludes or grails.plugin.includes leaves it out";

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Map<String, Object> attributes = metadata.getAnnotationAttributes(ConditionalOnGrailsPlugin.class.getName());
        String pluginName = attributes == null ? null : (String) attributes.get("value");
        ConditionMessage.Builder message = ConditionMessage.forCondition(ConditionalOnGrailsPlugin.class,
                "'" + pluginName + "'");
        if (pluginName == null || pluginName.isBlank()) {
            return ConditionOutcome.noMatch(message.because("no plugin name was given"));
        }

        GrailsPluginManager pluginManager = pluginManagerOf(context.getBeanFactory());
        if (pluginManager == null) {
            return ConditionOutcome.noMatch(message.because("the context has no Grails plugin manager"));
        }

        GrailsPlugin plugin = pluginManager.getGrailsPlugin(pluginName);
        if (plugin == null) {
            return ConditionOutcome.noMatch(message.because(NOT_LOADED));
        }
        if (!plugin.supportsCurrentScopeAndEnvironment()) {
            return ConditionOutcome.noMatch(message.because("the plugin " + plugin.getName() +
                    " does not support the " + Environment.getCurrent().getName() + " environment"));
        }
        String[] activeProfiles = context.getEnvironment().getActiveProfiles();
        if (!plugin.isEnabled(activeProfiles)) {
            return ConditionOutcome.noMatch(message.because("the plugin " + plugin.getName() +
                    " is not enabled for the active profiles " + Arrays.toString(activeProfiles)));
        }
        return ConditionOutcome.match(message.found("loaded plugin").items(plugin.getName()));
    }

    /**
     * The plugin manager registered with this bean factory, and not one a parent factory holds. It is
     * read as a singleton, which creates nothing, since conditions are evaluated while the bean
     * definitions are still being registered.
     */
    private static GrailsPluginManager pluginManagerOf(ConfigurableListableBeanFactory beanFactory) {
        if (beanFactory == null) {
            return null;
        }
        Object pluginManager = beanFactory.getSingleton(GrailsPluginManager.BEAN_NAME);
        return pluginManager instanceof GrailsPluginManager ? (GrailsPluginManager) pluginManager : null;
    }

}
