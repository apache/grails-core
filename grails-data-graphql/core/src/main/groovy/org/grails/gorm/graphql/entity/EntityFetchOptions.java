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
package org.grails.gorm.graphql.entity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import graphql.execution.MergedField;
import graphql.language.Field;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.schema.DataFetchingEnvironment;

import org.grails.datastore.gorm.GormEnhancer;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.ToMany;
import org.grails.datastore.mapping.model.types.ToOne;

/**
 * Helper class to determine which properties should be eagerly
 * fetched based on the fields in a {@link DataFetchingEnvironment}.
 *
 * @author James Kleeh
 * @since 1.0.0
 */
public class EntityFetchOptions {

    private final Map<String, Association<?>> associations = new LinkedHashMap<>();
    protected final PersistentEntity entity;
    protected final Set<String> associationNames;
    protected final String propertyName;

    private static final String JOIN = "join";
    private static final String FETCH = "fetch";
    private static final int MAX_SCANNED_FIELDS = 16;

    public EntityFetchOptions(Class<?> entityClass) {
        this(entityClass, null);
    }

    public EntityFetchOptions(Class<?> entityClass, String projectionName) {
        this(GormEnhancer.findStaticApi(entityClass).getGormPersistentEntity(), projectionName);
    }

    public EntityFetchOptions(PersistentEntity entity) {
        this(entity, null);
    }

    /**
     * Designed for use when a projection query is used. The fetch arguments
     * need to be prepended with the projection property name.
     *
     * @param entity The {@link PersistentEntity} being queried
     * @param projectionName The name of the property being projected
     */
    public EntityFetchOptions(PersistentEntity entity, String projectionName) {
        if (entity == null) {
            throw new IllegalArgumentException("Cannot retrieve fetch options for a null entity. Is GORM initialized?");
        }

        this.entity = entity;
        this.propertyName = projectionName;
        for (Association<?> association : entity.getAssociations()) {
            associations.put(association.getName(), association);
        }

        associationNames = associations.keySet();
    }

    /**
     * @return The associations of the {@link PersistentEntity}. The key
     * is the property name and the value is the association.
     */
    public Map<String, Association<?>> getAssociations() {
        return associations;
    }

    protected boolean isForeignKeyInChild(Association<?> association) {
        return association instanceof ToOne<?> toOne && toOne.isForeignKeyInChild() || association instanceof ToMany;
    }

    protected void handleField(String parentName, Field selectedField, Set<String> joinProperties) {
        String resolvedName;

        if (parentName != null) {
            resolvedName = parentName + "." + selectedField.getName();
        } else {
            resolvedName = selectedField.getName();
        }

        Association<?> association = associations.get(selectedField.getName());

        PersistentEntity entity = association.getAssociatedEntity();

        if (entity == null) {
            joinProperties.add(resolvedName);
            return;
        }

        final SelectionSet set = selectedField.getSelectionSet();
        // SelectionSet#getSelections() is declared to return a raw List<Selection> in graphql-java itself,
        // so there's no parameterized type available to hold its result without an unchecked cast.
        @SuppressWarnings("rawtypes")
        List<Selection> selections = (set == null ? List.of() : set.getSelections());

        if (!association.isEmbedded()) {
            if (isForeignKeyInChild(association)) {
                joinProperties.add(resolvedName);
            }
            else if (selections.size() == 1 && selections.getFirst() instanceof Field field) {
                if (!entity.isIdentityName(field.getName())) {
                    joinProperties.add(resolvedName);
                }
            }
            else {
                joinProperties.add(resolvedName);
            }
        }

        List<Field> fields = new ArrayList<>();

        for (Selection<?> selection : selections) {
            if (selection instanceof Field field) {
                if (field.getName().equals(association.getReferencedPropertyName())) {
                    if (field.getSelectionSet() != null) {
                        List<Field> nestedFields = new ArrayList<>();
                        addSelectedFields(field, nestedFields);
                        joinProperties.addAll(getJoinProperties(nestedFields));
                    }
                }
                else {
                    fields.add(field);
                }
            }
        }

        if (selectsAssociation(entity, fields)) {
            joinProperties.addAll(new EntityFetchOptions(entity, resolvedName).getJoinProperties(fields));
        }
    }

    private static void addSelectedFields(Field parent, List<Field> fields) {
        if (parent.getSelectionSet() != null) {
            for (Selection<?> selection : parent.getSelectionSet().getSelections()) {
                if (selection instanceof Field field) {
                    fields.add(field);
                }
            }
        }
    }

    private static boolean selectsAssociation(PersistentEntity entity, List<Field> fields) {
        if (fields.isEmpty()) {
            return false;
        }
        if (fields.size() > MAX_SCANNED_FIELDS) {
            // the client decides how many fields it selects, so a long selection is not scanned for each association
            Set<String> fieldNames = new HashSet<>();
            for (Field field : fields) {
                fieldNames.add(field.getName());
            }
            for (Association<?> association : entity.getAssociations()) {
                if (fieldNames.contains(association.getName())) {
                    return true;
                }
            }
            return false;
        }
        for (Association<?> association : entity.getAssociations()) {
            for (Field field : fields) {
                if (field.getName().equals(association.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    public Set<String> getJoinProperties(List<Field> fields) {
        return getJoinProperties(fields, false);
    }

    /**
     * Designed for internal use to inspect nested selections
     *
     * @param fields The list of fields to search
     * @param skipCollections Whether to exclude associations that are collections
     * @return The list of properties to eagerly fetch
     */
    public Set<String> getJoinProperties(List<Field> fields, boolean skipCollections) {
        Set<String> joinProperties = new HashSet<>();

        if (fields != null) {
            for (Field field : fields) {
                if (associationNames.contains(field.getName()) &&
                        !(skipCollections && associations.get(field.getName()) instanceof ToMany)) {
                    handleField(propertyName, field, joinProperties);
                }
            }
        }

        return joinProperties;
    }

    public Set<String> getJoinProperties(DataFetchingEnvironment environment) {
        return getJoinProperties(environment, false);
    }

    /**
     * Inspects the environment for requested fields and compares
     * against the {@link PersistentEntity} associations to determine
     * which fields should be eagerly fetched.
     *
     * @param environment The data fetching environment
     * @param skipCollections Whether to exclude associations that are collections
     * @return The list of properties to eagerly fetch
     */
    public Set<String> getJoinProperties(DataFetchingEnvironment environment, boolean skipCollections) {
        MergedField environmentMergedField = environment.getMergedField();

        List<Field> fields = new ArrayList<>();
        if (environmentMergedField != null) {
            for (Field field : environmentMergedField.getFields()) {
                addSelectedFields(field, fields);
            }
        }

        return getJoinProperties(fields, skipCollections);
    }

    /**
     * Creates the fetch argument prepared to pass to {@link grails.gorm.DetachedCriteria#list(Map)}
     *
     * @param properties The properties to fetch
     * @return The fetch argument
     */
    public Map<String, Map<String, String>> getFetchArgument(Set<String> properties) {
        if (properties.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Map<String, Map<String, String>> arguments = new LinkedHashMap<>(1);
        Map<String, String> joins = new LinkedHashMap<>(properties.size());

        for (String prop: properties) {
            joins.put(prop, JOIN);
        }
        arguments.put(FETCH, joins);
        return arguments;
    }

    public Map<String, Map<String, String>> getFetchArgument(DataFetchingEnvironment environment) {
        return getFetchArgument(environment, false);
    }

    /**
     * Inspects the environment for requested fields and compares
     * against the {@link PersistentEntity} associations to determine
     * which fields should be eagerly fetched. Creates the fetch argument
     * prepared to pass to {@link grails.gorm.DetachedCriteria#list(Map)}
     *
     * @param environment The fetching environment
     * @param skipCollections Whether to exclude associations that are collections
     * @return The fetch argument
     */
    public Map<String, Map<String, String>> getFetchArgument(DataFetchingEnvironment environment, boolean skipCollections) {
        return getFetchArgument(getJoinProperties(environment, skipCollections));
    }
}
