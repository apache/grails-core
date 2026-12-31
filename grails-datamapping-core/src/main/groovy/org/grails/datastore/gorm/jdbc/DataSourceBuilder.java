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
package org.grails.datastore.gorm.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import javax.sql.DataSource;

import org.jspecify.annotations.NonNull;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.util.ClassUtils;

import org.grails.datastore.mapping.core.exceptions.ConfigurationException;

/**
 * NOTE: Forked from Spring Boot logic to avoid hard dependency on Boot.
 * Convenience class for building a {@link DataSource} with common implementations and
 * properties. If HikariCP, Tomcat JDBC Pool or Commons DBCP are on the classpath one of them
 * will be selected (in that order with HikariCP first, as Spring Boot does). Without any of
 * them, Spring's {@code DriverManagerDataSource} is used, which does not pool connections.
 * In the interest of a uniform interface, and so that there can be a fallback to an embedded
 * database if one can be detected on the classpath, only a small set of common configuration
 * properties are supported. To inject additional properties into the result you can downcast
 * it, or use {@code @ConfigurationProperties}.
 *
 * @author Dave Syer
 * @author Graeme Rocher
 * @since 1.1.0
 */
public class DataSourceBuilder {

    private static final String[] DATA_SOURCE_TYPE_NAMES = new String[]{
        "com.zaxxer.hikari.HikariDataSource",
        "org.apache.tomcat.jdbc.pool.DataSource",
        "org.apache.commons.dbcp.BasicDataSource",
        "org.apache.commons.dbcp2.BasicDataSource",
        "org.springframework.jdbc.datasource.DriverManagerDataSource"
    };

    private Class<? extends DataSource> type;

    private final ClassLoader classLoader;

    private final Map<String, String> properties = new HashMap<>();
    private boolean pooled = true;
    private boolean readOnly = false;

    public static DataSourceBuilder create() {
        return new DataSourceBuilder(null);
    }

    public static DataSourceBuilder create(ClassLoader classLoader) {
        return new DataSourceBuilder(classLoader);
    }

    public DataSourceBuilder(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    public DataSource build() {
        Class<? extends DataSource> type = getType();
        DataSource result = BeanUtils.instantiateClass(type);
        maybeGetDriverClassName();
        bind(result);
        return result;
    }

    private void maybeGetDriverClassName() {
        if (!this.properties.containsKey("driverClassName") &&
                this.properties.containsKey("url")) {
            String url = this.properties.get("url");
            String driverClass = DatabaseDriver.fromJdbcUrl(url).getDriverClassName();
            this.properties.put("driverClassName", driverClass);
            this.properties.put("driver", driverClass);
        }
    }

    private void bind(DataSource result) {
        if (properties.containsKey("dbProperties") && properties.containsKey("dataSourceProperties")) {
            throw new ConfigurationException("Cannot specify both dbProperties and dataSourceProperties");
        }
        if (properties.containsKey("healthCheckProperties")) {
            coerceDbProperties("healthCheckProperties");
        }
        if (properties.containsKey("dbProperties")) {
            coerceDbProperties("dbProperties");
        }
        if (properties.containsKey("dataSourceProperties")) {
            coerceDbProperties("dataSourceProperties");
        }
        MutablePropertyValues properties = new MutablePropertyValues(this.properties);
        RelaxedDataBinder dataBinder = new RelaxedDataBinder(result).withAlias("url", "jdbcUrl")
                .withAlias("username", "user")
                // The HikariConfig's property name is dataSourceProperties, not dbProperties so support both or either way being defined in config
                .withAlias("dbProperties", "dataSourceProperties")
                .withAlias("dataSourceProperties", "dbProperties");
        if (!hasProperty("readOnly")) {
            // readOnly is passed as defaultReadOnly, which is what HikariCP calls readOnly. The binder keeps only one
            // value for a property, so the alias must not compete with a readOnly pool property.
            dataBinder.withAlias("defaultReadOnly", "readOnly");
        }
        dataBinder.bind(properties);
    }

    private boolean hasProperty(String name) {
        for (String candidate : new RelaxedNames(name)) {
            if (this.properties.containsKey(candidate)) {
                return true;
            }
        }
        return false;
    }

    public DataSourceBuilder properties(Map<String, String> properties) {
        this.properties.putAll(properties);
        return this;
    }

    /**
     * Coerces the dbProperties value into a flat {@link Properties} object suitable for
     * passing to the underlying DataSource (e.g. HikariCP's dataSourceProperties).
     *
     * <p>When dbProperties originate from a Groovy ConfigSlurper DSL, dotted keys like
     * {@code "oracle.jdbc.sendBooleanAsNativeBoolean"} are expanded into nested maps:
     * {@code {oracle: {jdbc: {sendBooleanAsNativeBoolean: false}}}}. This method
     * recursively flattens such nested maps back into dotted string keys.</p>
     *
     * <p>When dbProperties originate from YAML configuration, the keys are already flat
     * strings and are simply converted to a Properties object.</p>
     */
    @SuppressWarnings("unchecked")
    private void coerceDbProperties(String keyname) {
        Map<String, Object> propertiesMap = (Map<String, Object>) (Map<?, ?>) this.properties;
        Object dbPropertiesObject = propertiesMap.get(keyname);
        if (dbPropertiesObject instanceof Map<?, ?> dbProperties) {
            Properties properties = new Properties();
            flattenMap("", dbProperties, properties);
            propertiesMap.put(keyname, properties);
        }
    }

    private void flattenMap(String prefix, Map<?, ?> map, Properties target) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = prefix.isEmpty() ? entry.getKey().toString() : prefix + "." + entry.getKey().toString();
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> nestedMap) {
                flattenMap(key, nestedMap, target);
            } else if (value != null) {
                target.put(key, value.toString());
            }
        }
    }

    public DataSourceBuilder type(Class<? extends DataSource> type) {
        this.type = type;
        return this;
    }

    public DataSourceBuilder url(String url) {
        this.properties.put("url", url);
        return this;
    }

    public DataSourceBuilder driverClassName(String driverClassName) {
        this.properties.put("driverClassName", driverClassName);
        return this;
    }

    public DataSourceBuilder username(String username) {
        this.properties.put("username", username);
        return this;
    }

    public DataSourceBuilder password(String password) {
        this.properties.put("password", password);
        return this;
    }

    @SuppressWarnings("unchecked")
    public Class<? extends DataSource> findType() {

        if (this.type != null) {
            return this.type;
        } else if (!pooled) {
            if (this.readOnly) {
                return ReadOnlyDriverManagerDataSource.class;
            } else {
                return org.springframework.jdbc.datasource.DriverManagerDataSource.class;
            }
        }

        for (String name : DATA_SOURCE_TYPE_NAMES) {
            try {
                return (Class<? extends DataSource>) ClassUtils.forName(name,
                        this.classLoader);
            } catch (Exception ex) {
                // Swallow and continue
            }
        }
        throw new ConfigurationException("No connection pool implementation found on classpath (example commons-dbcp, tomcat-pool etc.)");
    }

    private Class<? extends DataSource> getType() {
        Class<? extends DataSource> type = findType();
        if (type != null) {
            return type;
        }
        throw new IllegalStateException("No supported DataSource type found");
    }

    public void setPooled(boolean pooled) {
        this.pooled = pooled;
    }

    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }

    protected static class ReadOnlyDriverManagerDataSource extends DriverManagerDataSource {

        @Override
        protected @NonNull Connection getConnectionFromDriverManager(@NonNull final String url, @NonNull final Properties props) throws SQLException {
            Connection connection = super.getConnectionFromDriverManager(url, props);
            connection.setReadOnly(true);
            return connection;
        }
    }
}
