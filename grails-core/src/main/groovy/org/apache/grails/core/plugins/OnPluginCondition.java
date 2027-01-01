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
package org.apache.grails.core.plugins;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import grails.plugins.GrailsPluginManager;
import grails.plugins.condition.ConditionalOnMissingPlugin;
import grails.plugins.condition.ConditionalOnPlugin;

/**
 * {@link SpringBootCondition} backing {@link ConditionalOnPlugin} and {@link ConditionalOnMissingPlugin}.
 *
 * <p>Resolves active plugins and capabilities from the {@link PluginDiscovery} singleton promoted into the
 * bean factory (or from {@link GrailsPluginManager} when present).</p>
 *
 * @since 10.0
 */
public class OnPluginCondition extends SpringBootCondition {

    private static final String ON_PLUGIN = ConditionalOnPlugin.class.getName();
    private static final String ON_MISSING_PLUGIN = ConditionalOnMissingPlugin.class.getName();

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        PluginLookup lookup = resolveLookup(context);
        List<ConditionMessage> matchMessages = new ArrayList<>();

        Map<String, Object> presentAttrs = metadata.getAnnotationAttributes(ON_PLUGIN);
        if (presentAttrs != null) {
            ConditionOutcome outcome = evaluatePresent(lookup, presentAttrs);
            if (!outcome.isMatch()) {
                return outcome;
            }
            matchMessages.add(outcome.getConditionMessage());
        }

        Map<String, Object> missingAttrs = metadata.getAnnotationAttributes(ON_MISSING_PLUGIN);
        if (missingAttrs != null) {
            ConditionOutcome outcome = evaluateMissing(lookup, missingAttrs);
            if (!outcome.isMatch()) {
                return outcome;
            }
            matchMessages.add(outcome.getConditionMessage());
        }

        return ConditionOutcome.match(ConditionMessage.of(matchMessages));
    }

    private static ConditionOutcome evaluatePresent(PluginLookup lookup, Map<String, Object> attrs) {
        ConditionMessage.Builder message = ConditionMessage.forCondition(ConditionalOnPlugin.class);
        String[] plugins = attrs.get("value") instanceof String[] arr ? arr : new String[0];
        String[] capabilities = attrs.get("capabilities") instanceof String[] arr ? arr : new String[0];
        String version = attrs.get("version") instanceof String s && !s.isBlank() ? s.trim() : "*";

        List<String> missingPlugins = new ArrayList<>();
        for (String name : plugins) {
            boolean found = "*".equals(version) ? lookup.hasPlugin(name) : lookup.hasPlugin(name, version);
            if (!found) {
                missingPlugins.add("*".equals(version) ? name : name + ":" + version);
            }
        }
        List<String> missingCapabilities = new ArrayList<>();
        for (String capability : capabilities) {
            if (!lookup.hasCapability(capability)) {
                missingCapabilities.add(capability);
            }
        }
        if (!missingPlugins.isEmpty() || !missingCapabilities.isEmpty()) {
            List<String> reasons = new ArrayList<>();
            if (!missingPlugins.isEmpty()) {
                reasons.add("missing required plugin(s) " + missingPlugins);
            }
            if (!missingCapabilities.isEmpty()) {
                reasons.add("missing required capability(ies) " + missingCapabilities);
            }
            return ConditionOutcome.noMatch(message.because(String.join("; ", reasons)));
        }
        return ConditionOutcome.match(message.because("all required plugins and capabilities are active"));
    }

    private static ConditionOutcome evaluateMissing(PluginLookup lookup, Map<String, Object> attrs) {
        ConditionMessage.Builder message = ConditionMessage.forCondition(ConditionalOnMissingPlugin.class);
        String[] plugins = attrs.get("value") instanceof String[] arr ? arr : new String[0];
        String[] capabilities = attrs.get("capabilities") instanceof String[] arr ? arr : new String[0];

        List<String> presentPlugins = new ArrayList<>();
        for (String name : plugins) {
            if (lookup.hasPlugin(name)) {
                presentPlugins.add(name);
            }
        }
        List<String> presentCapabilities = new ArrayList<>();
        for (String capability : capabilities) {
            if (lookup.hasCapability(capability)) {
                presentCapabilities.add(capability);
            }
        }
        if (!presentPlugins.isEmpty() || !presentCapabilities.isEmpty()) {
            List<String> reasons = new ArrayList<>();
            if (!presentPlugins.isEmpty()) {
                reasons.add("active plugin(s) " + presentPlugins + " present");
            }
            if (!presentCapabilities.isEmpty()) {
                reasons.add("active capability(ies) " + presentCapabilities + " present");
            }
            return ConditionOutcome.noMatch(message.because(String.join("; ", reasons)));
        }
        return ConditionOutcome.match(message.because("none of the excluded plugins or capabilities are active"));
    }

    private static PluginLookup resolveLookup(ConditionContext context) {
        ConfigurableListableBeanFactory beanFactory = context.getBeanFactory();
        if (beanFactory != null) {
            Object discovery = beanFactory.getSingleton(PluginDiscovery.BEAN_NAME);
            if (discovery instanceof PluginDiscovery pluginDiscovery) {
                return new DiscoveryLookup(pluginDiscovery);
            }
            Object manager = beanFactory.getSingleton(GrailsPluginManager.BEAN_NAME);
            if (manager instanceof GrailsPluginManager pluginManager) {
                return new ManagerLookup(pluginManager);
            }
        }
        return EmptyLookup.INSTANCE;
    }

    private interface PluginLookup {
        boolean hasPlugin(String name);

        boolean hasPlugin(String name, String version);

        boolean hasCapability(String capability);
    }

    private record DiscoveryLookup(PluginDiscovery discovery) implements PluginLookup {
        @Override
        public boolean hasPlugin(String name) {
            return discovery.hasPlugin(name);
        }

        @Override
        public boolean hasPlugin(String name, String version) {
            return discovery.findPlugin(name, version) != null;
        }

        @Override
        public boolean hasCapability(String capability) {
            return discovery.hasCapability(capability);
        }
    }

    private record ManagerLookup(GrailsPluginManager manager) implements PluginLookup {
        @Override
        public boolean hasPlugin(String name) {
            return manager.hasGrailsPlugin(name);
        }

        @Override
        public boolean hasPlugin(String name, String version) {
            return manager.getGrailsPlugin(name, version) != null;
        }

        @Override
        public boolean hasCapability(String capability) {
            return manager.hasCapability(capability);
        }
    }

    private enum EmptyLookup implements PluginLookup {
        INSTANCE;

        @Override
        public boolean hasPlugin(String name) {
            return false;
        }

        @Override
        public boolean hasPlugin(String name, String version) {
            return false;
        }

        @Override
        public boolean hasCapability(String capability) {
            return false;
        }
    }
}
