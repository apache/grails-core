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

package org.grails.transaction;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartFactoryBean;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.ConstructorArgumentValues;
import org.springframework.beans.factory.config.RuntimeBeanReference;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.ManagedList;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.jta.JtaTransactionManager;
import org.springframework.util.ClassUtils;

import grails.config.Config;
import org.grails.config.PropertySourcesConfig;
import org.grails.spring.beans.factory.InstanceFactoryBean;

/**
 *  A {@link BeanDefinitionRegistryPostProcessor} for using the "Best Effort 1 Phase Commit" (BE1PC) in Grails
 *  applications when there are multiple data sources.
 *
 *  When the context contains multiple transactionManager beans, the bean with the name "transactionManager"
 *  will be renamed to "$primaryTransactionManager" and a new ChainedTransactionManager bean will be added with the name
 *  "transactionManager". All transactionManager beans will be registered in the ChainedTransactionManager bean.
 *
 *  The post processor checks if the previous transactionManager bean is an instance of {@link JtaTransactionManager}.
 *  In that case it will not do anything since it's assumed that JTA/XA is handling transactions spanning multiple datasources.
 *
 *  For performance reasons an additional dataSource can be marked as non-transactional by adding a property 'transactional = false' in
 *  it's dataSource configuration. This will leave the dataSource out of the transactions initiated by Grails transactions.
 *  This is the default behaviour in Grails versions before Grails 2.3.6 .
 *
 *
 * @author Lari Hotari
 * @since 2.3.6
 *
 */
public class ChainedTransactionManagerPostProcessor implements BeanDefinitionRegistryPostProcessor, Ordered {
    private static final String TRANSACTIONAL = "transactional";
    private static final String DEFAULT_TRANSACTION_MANAGER_BEAN_NAME_WHITELIST_PATTERN = "(?i).*transactionManager(_.+)?";
    private static final String DEFAULT_TRANSACTION_MANAGER_INTERNAL_BEAN_NAME_BLACKLIST_PATTERN = "(?i)chainedTransactionManagerPostProcessor|transactionManagerPostProcessor|.*PostProcessor";
    public static final String DATA_SOURCE_SETTING = "dataSource";
    public static final String DATA_SOURCES_SETTING = "dataSources";
    public static final String DATA_SOURCES_PREFIX = "dataSources.";
    private String beanNameWhitelistPattern = DEFAULT_TRANSACTION_MANAGER_BEAN_NAME_WHITELIST_PATTERN;
    private String beanNameBlacklistPattern = null;
    private String beanNameInternalBlacklistPattern = DEFAULT_TRANSACTION_MANAGER_INTERNAL_BEAN_NAME_BLACKLIST_PATTERN;
    private static final Pattern SUFFIX_PATTERN = Pattern.compile("^transactionManager_(.+)$");
    private static final String PRIMARY_TRANSACTION_MANAGER = "$primaryTransactionManager";
    private static final String TRANSACTION_MANAGER = "transactionManager";
    private static final String READONLY = "readOnly";
    private static final String DATASTORE_INSTANCE_FACTORY_BEAN_CLASS_NAME =
            "org.grails.datastore.gorm.bootstrap.support.InstanceFactoryBean";
    private static final ThreadLocal<String[]> TRANSACTION_MANAGER_BEAN_NAMES = new ThreadLocal<>();

    private Config config;

    private Map<String, Map> dsConfigs;

    public ChainedTransactionManagerPostProcessor(Config config) {
        this(config, null, null);
    }

    public ChainedTransactionManagerPostProcessor(Config config, String whitelistPattern, String blacklistPattern) {
        this.config = config;
        if (whitelistPattern != null) {
            beanNameWhitelistPattern = whitelistPattern;
        }
        if (blacklistPattern != null) {
            beanNameBlacklistPattern = blacklistPattern;
        }
    }

    public ChainedTransactionManagerPostProcessor() {
        this(new PropertySourcesConfig(), null, null);
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {

    }

    protected void registerAdditionalTransactionManagers(BeanDefinitionRegistry registry, BeanDefinition chainedTransactionManagerBeanDefinition, ManagedList<RuntimeBeanReference> transactionManagerRefs) {
        String[] allBeanNames = getTransactionManagerBeanNames(registry);
        for (String beanName : allBeanNames) {
            BeanDefinition beanDefinition = registry.getBeanDefinition(beanName);
            if (!TRANSACTION_MANAGER.equals(beanName) && !PRIMARY_TRANSACTION_MANAGER.equals(beanName) && isValidTransactionManagerBeanDefinition(beanName, beanDefinition)) {
                String suffix = resolveDataSourceSuffix(beanName);
                if (!isNotTransactional(suffix)) {
                    transactionManagerRefs.add(new RuntimeBeanReference(beanName));
                }
            }
        }
    }

    protected static String[] getTransactionManagerBeanNames(BeanDefinitionRegistry registry) {
        String[] names = TRANSACTION_MANAGER_BEAN_NAMES.get();
        if (names != null) {
            return names;
        }
        return resolveTransactionManagerBeanNames(registry);
    }

    private static String[] resolveTransactionManagerBeanNames(BeanDefinitionRegistry registry) {
        if (registry instanceof ListableBeanFactory) {
            return findTransactionManagerBeanNames(registry, (ListableBeanFactory) registry);
        }
        return registry.getBeanDefinitionNames();
    }

    private static String[] findTransactionManagerBeanNames(BeanDefinitionRegistry registry, ListableBeanFactory beanFactory) {
        Set<String> singletonNames = new LinkedHashSet<>(Arrays.asList(
                beanFactory.getBeanNamesForType(PlatformTransactionManager.class, false, false)));
        ConfigurableListableBeanFactory configurableBeanFactory = resolveConfigurableBeanFactory(registry);
        Set<String> names = new LinkedHashSet<>();
        for (String candidateName : beanFactory.getBeanNamesForType(PlatformTransactionManager.class, true, false)) {
            if (singletonNames.contains(candidateName) ||
                    isUninstantiatedSingletonFactoryBeanProduct(candidateName, registry, configurableBeanFactory)) {
                names.add(candidateName);
            }
        }
        names.addAll(singletonNames);
        return names.toArray(new String[0]);
    }

    private static ConfigurableListableBeanFactory resolveConfigurableBeanFactory(BeanDefinitionRegistry registry) {
        if (registry instanceof ConfigurableListableBeanFactory) {
            return (ConfigurableListableBeanFactory) registry;
        }
        if (registry instanceof ConfigurableApplicationContext) {
            return ((ConfigurableApplicationContext) registry).getBeanFactory();
        }
        return null;
    }

    private static boolean isUninstantiatedSingletonFactoryBeanProduct(
            String beanName,
            BeanDefinitionRegistry registry,
            ConfigurableListableBeanFactory beanFactory) {
        if (BeanFactoryUtils.isFactoryDereference(beanName) || !registry.containsBeanDefinition(beanName)) {
            return false;
        }
        if (beanFactory != null && beanFactory.containsSingleton(beanName)) {
            return false;
        }
        if (beanFactory == null && registry instanceof SingletonBeanRegistry &&
                ((SingletonBeanRegistry) registry).containsSingleton(beanName)) {
            return false;
        }
        BeanDefinition beanDefinition = beanFactory != null ?
                beanFactory.getMergedBeanDefinition(beanName) :
                registry.getBeanDefinition(beanName);
        if (beanDefinition.isAbstract() || !beanDefinition.isSingleton()) {
            return false;
        }
        if (beanFactory == null && beanDefinition.getParentName() != null) {
            return false;
        }
        if (beanDefinition.getFactoryMethodName() != null) {
            return false;
        }
        if (beanDefinition instanceof RootBeanDefinition &&
                ((RootBeanDefinition) beanDefinition).getDecoratedDefinition() != null) {
            return false;
        }
        Class<?> factoryBeanClass = resolveBeanClass(beanDefinition, beanFactory);
        if (beanDefinition instanceof RootBeanDefinition &&
                ((RootBeanDefinition) beanDefinition).getInstanceSupplier() != null &&
                (factoryBeanClass == null || !Modifier.isFinal(factoryBeanClass.getModifiers()))) {
            return false;
        }
        return isKnownSingletonFactoryBeanClass(factoryBeanClass);
    }

    private static Class<?> resolveBeanClass(BeanDefinition beanDefinition, ConfigurableListableBeanFactory beanFactory) {
        if (beanDefinition instanceof AbstractBeanDefinition) {
            AbstractBeanDefinition abd = (AbstractBeanDefinition) beanDefinition;
            if (abd.hasBeanClass()) {
                return abd.getBeanClass();
            }
        }
        String beanClassName = beanDefinition.getBeanClassName();
        if (beanClassName != null) {
            ClassLoader classLoader = beanFactory != null ?
                    beanFactory.getBeanClassLoader() :
                    ClassUtils.getDefaultClassLoader();
            try {
                return ClassUtils.forName(beanClassName, classLoader);
            }
            catch (ClassNotFoundException | LinkageError ex) {
                return null;
            }
        }
        return null;
    }

    private static boolean isKnownSingletonFactoryBeanClass(Class<?> factoryBeanClass) {
        if (factoryBeanClass == null ||
                factoryBeanClass.isInterface() ||
                Modifier.isAbstract(factoryBeanClass.getModifiers()) ||
                !FactoryBean.class.isAssignableFrom(factoryBeanClass)) {
            return false;
        }
        try {
            if (SmartFactoryBean.class.isAssignableFrom(factoryBeanClass) &&
                    factoryBeanClass.getMethod("isPrototype").getDeclaringClass() != SmartFactoryBean.class) {
                return false;
            }
            Class<?> isSingletonDeclaringClass = factoryBeanClass.getMethod("isSingleton").getDeclaringClass();
            return isSingletonDeclaringClass == FactoryBean.class ||
                    isSingletonDeclaringClass == InstanceFactoryBean.class ||
                    DATASTORE_INSTANCE_FACTORY_BEAN_CLASS_NAME.equals(isSingletonDeclaringClass.getName());
        }
        catch (NoSuchMethodException ex) {
            return false;
        }
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        if (!registry.containsBeanDefinition(TRANSACTION_MANAGER)) {
            return;
        }
        String[] previousNames = TRANSACTION_MANAGER_BEAN_NAMES.get();
        TRANSACTION_MANAGER_BEAN_NAMES.set(resolveTransactionManagerBeanNames(registry));
        try {
            if (countChainableTransactionManagerBeans(registry) > 1 && !hasJtaOrChainedTransactionManager(registry)) {
                BeanDefinition chainedTransactionManagerBeanDefinition = addChainedTransactionManager(registry);
                if (chainedTransactionManagerBeanDefinition instanceof AbstractBeanDefinition definition &&
                        ChainedTransactionManager.class.getName().equals(definition.getBeanClassName())) {
                    definition.setNonPublicAccessAllowed(false);
                }
                ManagedList<RuntimeBeanReference> transactionManagerRefs = createTransactionManagerBeanReferences(chainedTransactionManagerBeanDefinition);
                registerAdditionalTransactionManagers(registry, chainedTransactionManagerBeanDefinition, transactionManagerRefs);
            }
        }
        finally {
            if (previousNames != null) {
                TRANSACTION_MANAGER_BEAN_NAMES.set(previousNames);
            }
            else {
                TRANSACTION_MANAGER_BEAN_NAMES.remove();
            }
        }
    }

    protected ManagedList<RuntimeBeanReference> createTransactionManagerBeanReferences(
            BeanDefinition chainedTransactionManagerBeanDefinition) {
        ManagedList<RuntimeBeanReference> transactionManagerRefs = new ManagedList<>();
        ConstructorArgumentValues constructorValues = chainedTransactionManagerBeanDefinition.getConstructorArgumentValues();
        constructorValues.addIndexedArgumentValue(0, transactionManagerRefs);
        transactionManagerRefs.add(new RuntimeBeanReference(PRIMARY_TRANSACTION_MANAGER));
        return transactionManagerRefs;
    }

    protected BeanDefinition addChainedTransactionManager(BeanDefinitionRegistry registry) {
        renameBean(TRANSACTION_MANAGER, PRIMARY_TRANSACTION_MANAGER, registry);
        RootBeanDefinition beanDefinition = new RootBeanDefinition(ChainedTransactionManager.class);
        beanDefinition.setPrimary(true);
        beanDefinition.setNonPublicAccessAllowed(false);
        registry.registerBeanDefinition(TRANSACTION_MANAGER, beanDefinition);
        return beanDefinition;
    }

    protected boolean hasJtaOrChainedTransactionManager(BeanDefinitionRegistry registry) {
        Class<?> transactionManagerBeanClass = resolveTransactionManagerClass(registry);
        if (transactionManagerBeanClass == null) {
            return false;
        }
        boolean isJtaTransactionManager = JtaTransactionManager.class.isAssignableFrom(transactionManagerBeanClass);
        boolean isChainedTransactionManager = ChainedTransactionManager.class.isAssignableFrom(transactionManagerBeanClass);
        return isJtaTransactionManager || isChainedTransactionManager;
    }

    protected Class<?> resolveTransactionManagerClass(BeanDefinitionRegistry registry) {
        if (!registry.containsBeanDefinition(TRANSACTION_MANAGER)) {
            return null;
        }
        if (registry instanceof BeanFactory) {
            Class<?> type = ((BeanFactory) registry).getType(TRANSACTION_MANAGER, false);
            if (type != null) {
                return type;
            }
        }
        BeanDefinition transactionManagerBeanDefinition = registry.getBeanDefinition(TRANSACTION_MANAGER);
        String beanClassName = transactionManagerBeanDefinition.getBeanClassName();
        if (beanClassName == null) {
            return null;
        }
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        return ClassUtils.resolveClassName(beanClassName, classLoader);
    }

    protected int countChainableTransactionManagerBeans(BeanDefinitionRegistry registry) {
        int transactionManagerBeanCount = 0;
        for (String beanName : getTransactionManagerBeanNames(registry)) {
            BeanDefinition beanDefinition = registry.getBeanDefinition(beanName);
            if (isValidTransactionManagerBeanDefinition(beanName, beanDefinition)) {
                String suffix = resolveDataSourceSuffix(beanName);
                if (beanName.equals(TRANSACTION_MANAGER) || !isNotTransactional(suffix)) {
                    transactionManagerBeanCount++;
                }
            }
        }
        return transactionManagerBeanCount;
    }

    protected boolean isValidTransactionManagerBeanDefinition(String beanName, BeanDefinition beanDefinition) {
        return beanName.matches(beanNameWhitelistPattern) && (beanNameBlacklistPattern == null || !beanName.matches(beanNameBlacklistPattern)) && !beanName.matches(beanNameInternalBlacklistPattern);
    }

    protected boolean isNotTransactional(String suffix) {
        if (suffix == null || config == null) {
            return false;
        }
        Boolean transactional = config.getProperty(DATA_SOURCES_PREFIX + suffix + "." + TRANSACTIONAL, Boolean.class, null);
        if (transactional == null) {
            Boolean isReadOnly = config.getProperty(DATA_SOURCES_PREFIX + suffix + "." + READONLY, Boolean.class, null);
            if (isReadOnly != null && isReadOnly == true) {
                transactional = false;
            }
        }
        if (transactional != null) {
            return !transactional;
        }
        else {
            return false;
        }
    }

    protected String resolveDataSourceSuffix(String transactionManagerBeanName) {
        if (TRANSACTION_MANAGER.equals(transactionManagerBeanName)) {
            return "";
        } else {
            Matcher matcher = SUFFIX_PATTERN.matcher(transactionManagerBeanName);
            if (matcher.matches()) {
                return matcher.group(1);
            }
        }
        return null;
    }

    private static boolean renameBean(String oldName, String newName, BeanDefinitionRegistry registry) {
        if (!registry.containsBeanDefinition(oldName)) {
            return false;
        }
        // remove link to child beans
        Set<String> previousChildBeans = new LinkedHashSet<>();
        for (String bdName : getTransactionManagerBeanNames(registry)) {
            if (!oldName.equals(bdName)) {
                BeanDefinition bd = registry.getBeanDefinition(bdName);
                if (oldName.equals(bd.getParentName())) {
                    bd.setParentName(null);
                    previousChildBeans.add(bdName);
                }
            }
        }
        BeanDefinition oldBeanDefinition = registry.getBeanDefinition(oldName);
        oldBeanDefinition.setPrimary(false);
        registry.removeBeanDefinition(oldName);
        registry.registerBeanDefinition(newName, oldBeanDefinition);
        // re-link possible child beans to new parent name
        for (String bdName : previousChildBeans) {
            BeanDefinition bd = registry.getBeanDefinition(bdName);
            bd.setParentName(newName);
        }
        return true;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 200;
    }

    public void setConfig(Config config) {
        this.config = config;
    }

    public String getBeanNameWhitelistPattern() {
        return beanNameWhitelistPattern;
    }

    public void setBeanNameWhitelistPattern(String beanNameWhitelistPattern) {
        this.beanNameWhitelistPattern = beanNameWhitelistPattern;
    }

    public String getBeanNameBlacklistPattern() {
        return beanNameBlacklistPattern;
    }

    public void setBeanNameBlacklistPattern(String beanNameBlacklistPattern) {
        this.beanNameBlacklistPattern = beanNameBlacklistPattern;
    }

    public String getBeanNameInternalBlacklistPattern() {
        return beanNameInternalBlacklistPattern;
    }

    public void setBeanNameInternalBlacklistPattern(String beanNameInternalBlacklistPattern) {
        this.beanNameInternalBlacklistPattern = beanNameInternalBlacklistPattern;
    }
}
