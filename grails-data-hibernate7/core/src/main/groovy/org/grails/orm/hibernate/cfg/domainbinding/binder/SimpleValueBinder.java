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
package org.grails.orm.hibernate.cfg.domainbinding.binder;

import java.lang.reflect.Type;
import java.util.Optional;

import org.hibernate.boot.spi.MetadataBuildingContext;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;
import org.hibernate.mapping.BasicValue;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.DependantValue;
import org.hibernate.mapping.Formula;
import org.hibernate.mapping.SimpleValue;
import org.hibernate.mapping.Table;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.NonNull;

import org.apache.grails.data.hibernate7.core.json.GrailsJsonJavaType;
import org.apache.grails.datastore.core.json.JsonValueCodec;
import org.grails.datastore.mapping.model.types.TenantId;
import org.grails.orm.hibernate.cfg.ColumnConfig;
import org.grails.orm.hibernate.cfg.PersistentEntityNamingStrategy;
import org.grails.orm.hibernate.cfg.PropertyConfig;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentProperty;
import org.grails.orm.hibernate.cfg.domainbinding.util.BasicValueCreator;

@SuppressWarnings("PMD.NullAssignment")
public class SimpleValueBinder {

    private final MetadataBuildingContext metadataBuildingContext;
    private final ColumnConfigToColumnBinder columnConfigToColumnBinder;
    private final ColumnBinder columnBinder;
    private final BasicValueCreator basicValueCreator;

    /** Private constructor that accepts all collaborators. */
    private SimpleValueBinder(
            MetadataBuildingContext metadataBuildingContext,
            ColumnConfigToColumnBinder columnConfigToColumnBinder,
            ColumnBinder columnBinder,
            BasicValueCreator basicValueCreator) {
        this.metadataBuildingContext = metadataBuildingContext;
        this.columnConfigToColumnBinder = columnConfigToColumnBinder;
        this.columnBinder = columnBinder;
        this.basicValueCreator = basicValueCreator;
    }

    public SimpleValueBinder(
            MetadataBuildingContext metadataBuildingContext,
            PersistentEntityNamingStrategy namingStrategy,
            JdbcEnvironment jdbcEnvironment) {
        this(
                metadataBuildingContext,
                new ColumnConfigToColumnBinder(),
                new ColumnBinder(metadataBuildingContext, namingStrategy, jdbcEnvironment.getDialect()),
                new BasicValueCreator(metadataBuildingContext, jdbcEnvironment, namingStrategy));
    }

    public BasicValue bindBasicValue(
            @NonNull HibernatePersistentProperty property,
            HibernatePersistentProperty parentProperty,
            String path) {
        BasicValue basicValue = basicValueCreator.bindBasicValue(property);
        bindSimpleValue(property, parentProperty, basicValue, path);
        return basicValue;
    }

    /**
     * Gives a value Hibernate's JSON type: the JSON column type of the dialect, written and read by the
     * JSON format mapper of the session factory. A {@code String} holds the JSON document itself and
     * keeps its own Java type.
     */
    private static void bindJsonType(HibernatePersistentProperty property, BasicValue basicValue) {
        basicValue.setExplicitJdbcTypeAccess(
                typeConfiguration -> typeConfiguration.getJdbcTypeRegistry().getDescriptor(SqlTypes.JSON));
        if (property.getType() != String.class) {
            Type type = JsonValueCodec.typeOf(property);
            basicValue.setExplicitJavaTypeAccess(
                    typeConfiguration -> new GrailsJsonJavaType<>(type, typeConfiguration));
        }
    }

    public SimpleValue bindSimpleValue(
            @jakarta.annotation.Nonnull HibernatePersistentProperty property,
            HibernatePersistentProperty parentProperty,
            SimpleValue simpleValue,
            String path) {

        PropertyConfig propertyConfig = property.getHibernateMappedForm();
        boolean json = propertyConfig.isJson() && simpleValue instanceof BasicValue;
        String typeName = json ? null : property.getTypeName(simpleValue);
        if (json) {
            bindJsonType(property, (BasicValue) simpleValue);
        } else {
            simpleValue.setTypeName(typeName);
            simpleValue.setTypeParameters(property.getTypeParameters(simpleValue));
        }

        if (propertyConfig.isDerived() && !(property instanceof TenantId)) {
            Formula formula = new Formula();
            formula.setFormula(propertyConfig.getFormula());
            simpleValue.addFormula(formula);
        } else {
            Table table = simpleValue.getTable();

            Optional.ofNullable(propertyConfig.getColumns())
                    .filter(list -> !list.isEmpty())
                    .orElse(java.util.Arrays.asList(new ColumnConfig[] {null}))
                    .forEach(cc -> {
                        Column column = new Column();
                        columnConfigToColumnBinder.bindColumnConfigToColumn(column, cc, propertyConfig);
                        columnBinder.bindColumn(property, parentProperty, column, cc, path, table, typeName);
                        if (simpleValue instanceof DependantValue) {
                            column.setNullable(true);
                        }
                        if (table != null) {
                            table.addColumn(column);
                        }
                        simpleValue.addColumn(column);
                    });
        }
        return simpleValue;
    }
}
