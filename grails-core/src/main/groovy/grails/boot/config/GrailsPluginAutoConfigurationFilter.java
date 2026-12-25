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
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package grails.boot.config;

import java.util.Arrays;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurationImportFilter;
import org.springframework.boot.autoconfigure.AutoConfigurationMetadata;

import org.apache.grails.core.plugins.PluginDiscovery;

/**
 * Excludes generated Grails plugin {@code beans} sibling auto-configurations whose declaring
 * {@code Plugin} class was deactivated by {@code @Conditional} annotations during plugin discovery.
 *
 * @since 10.0
 */
public class GrailsPluginAutoConfigurationFilter implements AutoConfigurationImportFilter, BeanFactoryAware {

    private static final Logger LOG = LoggerFactory.getLogger(GrailsPluginAutoConfigurationFilter.class);

    private @Nullable BeanFactory beanFactory;

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        this.beanFactory = beanFactory;
    }

    @Override
    public boolean[] match(String[] autoConfigurationClasses, AutoConfigurationMetadata autoConfigurationMetadata) {
        boolean[] matches = new boolean[autoConfigurationClasses.length];
        Arrays.fill(matches, true);
        Set<String> excluded = resolveExcludedAutoConfigurations();
        if (excluded.isEmpty()) {
            return matches;
        }
        for (int i = 0; i < autoConfigurationClasses.length; i++) {
            String candidate = autoConfigurationClasses[i];
            if (candidate != null && excluded.contains(candidate)) {
                matches[i] = false;
            }
        }
        return matches;
    }

    private Set<String> resolveExcludedAutoConfigurations() {
        if (beanFactory instanceof ConfigurableListableBeanFactory clbf) {
            Object singleton = clbf.getSingleton(PluginDiscovery.BEAN_NAME);
            if (singleton instanceof PluginDiscovery discovery) {
                return discovery.getExcludedAutoConfigurations();
            }
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("PluginDiscovery bean [{}] is not registered; skipping Grails plugin auto-configuration filtering",
                    PluginDiscovery.BEAN_NAME);
        }
        return Set.of();
    }
}
