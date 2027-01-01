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

import java.util.List;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Records Grails plugin discovery activation and exclusion outcomes into Spring Boot's
 * {@link ConditionEvaluationReport} so both {@code --debug} startup reports and Spring Boot
 * Actuator's {@code /actuator/conditions} endpoint explain why every Grails plugin was activated
 * or excluded.
 *
 * @since 10.0
 */
public final class PluginConditionEvaluationReporter {

    private static final Condition GRAILS_PLUGIN_DISCOVERY_CONDITION = new GrailsPluginDiscoveryCondition();

    private PluginConditionEvaluationReporter() {
    }

    /**
     * Publishes all active and excluded plugins from {@code discovery} into the bean factory's
     * {@link ConditionEvaluationReport}.
     */
    public static void record(ConfigurableListableBeanFactory beanFactory, PluginDiscovery discovery) {
        if (beanFactory == null || discovery == null) {
            return;
        }
        ConditionEvaluationReport report = ConditionEvaluationReport.get(beanFactory);
        List<PluginInfo> active;
        try {
            active = discovery.getPluginsInTopologicalOrder();
        }
        catch (IllegalStateException ignored) {
            return;
        }
        int order = 1;
        for (PluginInfo plugin : active) {
            String source = plugin.getPluginClass().getName();
            if (report.getConditionAndOutcomesBySource().containsKey(source)) {
                order++;
                continue;
            }
            String versionSuffix = plugin.getPluginVersion() != null ? " v" + plugin.getPluginVersion() : "";
            ConditionOutcome outcome = ConditionOutcome.match(
                    ConditionMessage.forCondition("GrailsPlugin")
                            .because("plugin [" + plugin.getName() + "]" + versionSuffix +
                                    " activated (order #" + order + ")"));
            report.recordConditionEvaluation(source, GRAILS_PLUGIN_DISCOVERY_CONDITION, outcome);
            order++;
        }
        for (PluginDiscovery.ExcludedPlugin excluded : discovery.getExcludedPlugins()) {
            String source = excluded.pluginClass();
            if (source == null || source.isBlank() || report.getConditionAndOutcomesBySource().containsKey(source)) {
                continue;
            }
            ConditionOutcome outcome = ConditionOutcome.noMatch(
                    ConditionMessage.forCondition("GrailsPlugin")
                            .because("plugin [" + excluded.name() + "] excluded (" +
                                    excluded.category() + "): " + excluded.reason()));
            report.recordConditionEvaluation(source, GRAILS_PLUGIN_DISCOVERY_CONDITION, outcome);
        }
    }

    private static final class GrailsPluginDiscoveryCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return true;
        }
    }
}
