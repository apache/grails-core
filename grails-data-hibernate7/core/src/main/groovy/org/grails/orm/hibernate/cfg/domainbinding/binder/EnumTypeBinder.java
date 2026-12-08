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

import java.util.Properties;

import jakarta.annotation.Nonnull;

import org.hibernate.boot.spi.MetadataBuildingContext;
import org.hibernate.mapping.BasicValue;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.Table;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.grails.orm.hibernate.cfg.ColumnConfig;
import org.grails.orm.hibernate.cfg.PersistentEntityNamingStrategy;
import org.grails.orm.hibernate.cfg.PropertyConfig;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateBasicProperty;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateEnumProperty;
import org.grails.orm.hibernate.cfg.domainbinding.util.ColumnNameForPropertyAndPathFetcher;
import org.grails.orm.hibernate.cfg.domainbinding.util.CreateKeyForProps;
import org.grails.orm.hibernate.cfg.domainbinding.util.GrailsEnumType;

import static org.grails.orm.hibernate.cfg.domainbinding.binder.GrailsDomainBinder.ENUM_CLASS_PROP;

public class EnumTypeBinder {

    private static final Logger LOG = LoggerFactory.getLogger(EnumTypeBinder.class);

    private final MetadataBuildingContext metadataBuildingContext;
    private final ColumnNameForPropertyAndPathFetcher columnNameForPropertyAndPathFetcher;
    private final IndexBinder indexBinder;
    private final ColumnConfigToColumnBinder columnConfigToColumnBinder;
    private final PersistentEntityNamingStrategy namingStrategy;
    private final CreateKeyForProps createKeyForProps;
    private final StringColumnConstraintsBinder stringColumnConstraintsBinder = new StringColumnConstraintsBinder();

    public EnumTypeBinder(
            MetadataBuildingContext metadataBuildingContext,
            ColumnNameForPropertyAndPathFetcher columnNameForPropertyAndPathFetcher,
            PersistentEntityNamingStrategy namingStrategy) {
        this(
                metadataBuildingContext,
                columnNameForPropertyAndPathFetcher,
                new IndexBinder(),
                new ColumnConfigToColumnBinder(),
                namingStrategy);
    }

    protected EnumTypeBinder(
            MetadataBuildingContext metadataBuildingContext,
            ColumnNameForPropertyAndPathFetcher columnNameForPropertyAndPathFetcher,
            IndexBinder indexBinder,
            ColumnConfigToColumnBinder columnConfigToColumnBinder,
            PersistentEntityNamingStrategy namingStrategy) {
        this(
                metadataBuildingContext,
                columnNameForPropertyAndPathFetcher,
                indexBinder,
                columnConfigToColumnBinder,
                namingStrategy,
                new CreateKeyForProps(columnNameForPropertyAndPathFetcher, metadataBuildingContext.getMetadataCollector()));
    }

    protected EnumTypeBinder(
            MetadataBuildingContext metadataBuildingContext,
            ColumnNameForPropertyAndPathFetcher columnNameForPropertyAndPathFetcher,
            IndexBinder indexBinder,
            ColumnConfigToColumnBinder columnConfigToColumnBinder,
            PersistentEntityNamingStrategy namingStrategy,
            CreateKeyForProps createKeyForProps) {
        this.metadataBuildingContext = metadataBuildingContext;
        this.columnNameForPropertyAndPathFetcher = columnNameForPropertyAndPathFetcher;
        this.indexBinder = indexBinder;
        this.columnConfigToColumnBinder = columnConfigToColumnBinder;
        this.namingStrategy = namingStrategy;
        this.createKeyForProps = createKeyForProps;
    }

    public BasicValue bindEnumType(@Nonnull HibernateEnumProperty property, String path) {
        String columnName = property.resolveEnumColumnName(namingStrategy, columnNameForPropertyAndPathFetcher, path);
        BasicValue simpleValue = new BasicValue(metadataBuildingContext, property.getTable());
        Class<?> propertyType = property.getEnumType();
        PropertyConfig pc = property.getHibernateMappedForm();
        String typeName = property.getTypeName(propertyType);
        GrailsEnumType enumType = null;
        if (typeName != null) {
            simpleValue.setTypeName(typeName);
        } else {
            enumType = GrailsEnumType.fromString(pc.getEnumType());
            enumType.configure(simpleValue, propertyType);
        }
        Properties enumProperties = new Properties();
        enumProperties.put(ENUM_CLASS_PROP, propertyType.getName());
        simpleValue.setTypeParameters(enumProperties);

        Column column = new Column();
        if (property.getHibernateOwner().isTablePerHierarchySubclass() && LOG.isDebugEnabled()) {
            LOG.debug("[GrailsDomainBinder] Sub class property [{}] for column name [{}] forced to nullable",
                    property.getName(), columnName);
        }
        column.setNullable(property.isEnumColumnNullable());
        column.setValue(simpleValue);
        column.setName(columnName);
        Table t = simpleValue.getTable();
        t.addColumn(column);
        simpleValue.addColumn(column);
        // on a collection of enum values the constraints are those of the collection: maxSize is the number of its values,
        // and an allowed value is a whole collection, so neither is the length of the column of one value
        if ((enumType == GrailsEnumType.DEFAULT || enumType == GrailsEnumType.STRING) && !(property instanceof HibernateBasicProperty)) {
            stringColumnConstraintsBinder.bindStringColumnConstraints(column, pc, null);
            // maxSize does not validate an enum value, so a value whose name is longer than the column would pass validation and
            // fail in the database: the column holds the longest name of the enum at least
            int longestName = 0;
            for (Object constant : propertyType.getEnumConstants()) {
                longestName = Math.max(longestName, ((Enum<?>) constant).name().length());
            }
            if (column.getLength() != null && column.getLength() < longestName) {
                column.setLength((long) longestName);
            }
        }
        createKeyForProps.createKeyForProps(property, path, t, columnName);

        if (!pc.getColumns().isEmpty()) {
            ColumnConfig columnConfig = pc.getColumns().get(0);
            column.setComment(columnConfig.getComment());
            column.setDefaultValue(columnConfig.getDefaultValue());
            column.setCustomRead(columnConfig.getRead());
            column.setCustomWrite(columnConfig.getWrite());
            indexBinder.bindIndex(columnName, column, columnConfig, t);
            columnConfigToColumnBinder.bindColumnConfigToColumn(column, columnConfig, pc);
        }
        return simpleValue;
    }

}
