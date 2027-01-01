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
package org.grails.orm.hibernate.cfg.domainbinding.generator;

import java.io.Serial;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;

import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.relational.QualifiedName;
import org.hibernate.boot.model.relational.QualifiedSequenceName;
import org.hibernate.boot.model.relational.QualifiedTableName;
import org.hibernate.boot.model.relational.SqlStringGenerationContext;
import org.hibernate.boot.model.relational.internal.SqlStringGenerationContextImpl;
import org.hibernate.dialect.Dialect;
import org.hibernate.generator.GeneratorCreationContext;
import org.hibernate.id.IncrementGenerator;
import org.hibernate.mapping.Column;

import org.grails.orm.hibernate.cfg.HibernateSimpleIdentity;
import org.grails.orm.hibernate.cfg.PersistentEntityNamingStrategy;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;

import static org.hibernate.id.PersistentIdentifierGenerator.CATALOG;
import static org.hibernate.id.PersistentIdentifierGenerator.SCHEMA;

/**
 * Grails-aware increment ID generator. Builds the standard {@link IncrementGenerator} parameters
 * from GORM mapping metadata and delegates entirely to the parent class — no reflection required.
 */
public class GrailsIncrementGenerator extends IncrementGenerator {

    @Serial
    private static final long serialVersionUID = 1L;
    private static final String TABLE_TOKEN_PREFIX = "grails_increment_table_";

    public GrailsIncrementGenerator(
            GeneratorCreationContext context,
            HibernateSimpleIdentity mappedId,
            GrailsHibernatePersistentEntity domainClass,
            PersistentEntityNamingStrategy namingStrategy) {

        configure(context, buildParams(context, mappedId, domainClass, namingStrategy));
        initialize(buildSqlContext(context));
    }

    protected Properties buildParams(
            GeneratorCreationContext context,
            HibernateSimpleIdentity mappedId,
            GrailsHibernatePersistentEntity domainClass,
            PersistentEntityNamingStrategy namingStrategy) {

        Properties params = new Properties();
        Optional.ofNullable(mappedId).map(HibernateSimpleIdentity::getProperties).ifPresent(params::putAll);

        params.put(TABLES, resolveTableNames(context, domainClass, namingStrategy));
        params.put(COLUMN, resolveColumnName(context, mappedId));

        Optional.ofNullable(domainClass.getHibernateMappedForm())
                .map(org.grails.orm.hibernate.cfg.Mapping::getTable)
                .ifPresent(table -> {
                    if (table.getCatalog() != null) params.put(CATALOG, table.getCatalog());
                    if (table.getSchema() != null) params.put(SCHEMA, table.getSchema());
                });

        return params;
    }

    protected String resolveTableNames(
            GeneratorCreationContext context,
            GrailsHibernatePersistentEntity domainClass,
            PersistentEntityNamingStrategy namingStrategy) {
        if (context.getRootClass() == null) {
            return domainClass.getTableName(namingStrategy);
        }
        var qualifiedTables = qualifiedTables(context);
        if (!qualifiedTables.isEmpty()) {
            return String.join(", ", qualifiedTables.keySet());
        }
        var dialect = context.getDatabase().getJdbcEnvironment().getDialect();
        return context.getRootClass().getIdentityTables().stream()
                .map(table -> table.getQuotedName(dialect))
                .collect(Collectors.joining(", "));
    }

    private Map<String, QualifiedTableName> qualifiedTables(GeneratorCreationContext context) {
        if (context.getRootClass() != null) {
            var identityTables = context.getRootClass().getIdentityTables();
            boolean heterogeneousNamespaces = identityTables.stream()
                    .map(table -> new TableNamespace(table.getCatalogIdentifier(), table.getSchemaIdentifier()))
                    .distinct()
                    .count() > 1;
            // Hibernate splits TABLES at commas even inside a quoted identifier.
            boolean containsSeparator = identityTables.stream().anyMatch(table -> table.getName().contains(","));
            if (heterogeneousNamespaces || containsSeparator || !identityTables.contains(context.getRootClass().getTable())) {
                Map<String, QualifiedTableName> qualifiedTables = new LinkedHashMap<>();
                int tableIndex = 0;
                for (var table : identityTables) {
                    qualifiedTables.put(TABLE_TOKEN_PREFIX + tableIndex++, table.getQualifiedTableName());
                }
                return qualifiedTables;
            }
        }
        return Map.of();
    }

    protected String resolveColumnName(GeneratorCreationContext context, HibernateSimpleIdentity mappedId) {
        if (context.getValue() != null) {
            Optional<String> boundColumn = context.getValue().getColumns().stream()
                    .findFirst()
                    .map(Column::getQuotedName);
            if (boundColumn.isPresent()) {
                return boundColumn.get();
            }
        }
        return Optional.ofNullable(mappedId)
                .map(HibernateSimpleIdentity::getColumn)
                .filter(name -> !name.contains("."))
                .orElse("id");
    }

    protected SqlStringGenerationContext buildSqlContext(GeneratorCreationContext context) {
        var database = context.getDatabase();
        var physicalName = database.getDefaultNamespace().getPhysicalName();

        SqlStringGenerationContext sqlContext = SqlStringGenerationContextImpl.fromExplicit(
                database.getJdbcEnvironment(),
                database,
                Optional.ofNullable(physicalName.catalog())
                        .map(Identifier::getCanonicalName)
                        .orElse(null),
                Optional.ofNullable(physicalName.schema())
                        .map(Identifier::getCanonicalName)
                        .orElse(null));
        SqlStringGenerationContext effectiveContext =
                Optional.ofNullable(context.getSqlStringGenerationContext()).orElse(sqlContext);
        var qualifiedTables = qualifiedTables(context);
        if (qualifiedTables.isEmpty()) {
            return effectiveContext;
        }
        return new QualifiedTableSqlContext(effectiveContext, qualifiedTables);
    }

    private record TableNamespace(Identifier catalog, Identifier schema) {
    }

    private record QualifiedTableSqlContext(
            SqlStringGenerationContext delegate,
            Map<String, QualifiedTableName> qualifiedTables) implements SqlStringGenerationContext {

        @Override
        public Dialect getDialect() {
            return delegate.getDialect();
        }

        @Override
        public Identifier toIdentifier(String text) {
            return delegate.toIdentifier(text);
        }

        @Override
        public Identifier getDefaultCatalog() {
            return delegate.getDefaultCatalog();
        }

        @Override
        public Identifier getDefaultSchema() {
            return delegate.getDefaultSchema();
        }

        @Override
        public String format(QualifiedTableName qualifiedName) {
            QualifiedTableName resolvedName = qualifiedTables.get(qualifiedName.getTableName().getText());
            return delegate.format(resolvedName != null ? resolvedName : qualifiedName);
        }

        @Override
        public String format(QualifiedSequenceName qualifiedName) {
            return delegate.format(qualifiedName);
        }

        @Override
        public String format(QualifiedName qualifiedName) {
            return delegate.format(qualifiedName);
        }

        @Override
        public String formatWithoutCatalog(QualifiedSequenceName qualifiedName) {
            return delegate.formatWithoutCatalog(qualifiedName);
        }

        @Override
        public boolean isMigration() {
            return delegate.isMigration();
        }
    }
}
