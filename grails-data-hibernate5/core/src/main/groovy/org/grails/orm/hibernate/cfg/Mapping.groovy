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
package org.grails.orm.hibernate.cfg

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import groovy.transform.builder.Builder
import groovy.transform.builder.SimpleStrategy

import org.springframework.beans.MutablePropertyValues
import org.springframework.validation.DataBinder

import org.grails.datastore.mapping.config.Entity
import org.grails.datastore.mapping.config.Property
import org.grails.datastore.mapping.model.config.GormProperties

/**
 * Models the mapping from GORM classes to the db.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@CompileStatic
@Builder(builderStrategy = SimpleStrategy, prefix = '')
class Mapping extends Entity<PropertyConfig> {

    /**
     * Custom hibernate user types
     */
    Map userTypes = [:]

    /**
     * Return a type name of the known custom user types
     */
    String getTypeName(Class theClass) {
        def type = userTypes[theClass]
        if (type == null) {
            return null
        }

        return type instanceof Class ? ((Class) type).name : type.toString()
    }

    /**
     * The table
     */
    Table table = new Table()

    /**
     * The table name
     */
    String getTableName() { table?.name }

    /**
     * Set the table name
     */
    void setTableName(String name) { table?.name = name }

    /**
     * Whether the class is versioned for optimistic locking
     */
    boolean versioned = true

    /**
     * Sets whether to use table-per-hierarchy or table-per-subclass mapping
     */
    boolean tablePerHierarchy = true

    /**
     * Sets whether to use table-per-concrete-class or table-per-subclass mapping
     */
    boolean tablePerConcreteClass = false

    /**
     * Sets whether packaged domain classes should be auto-imported in HQL queries
     */
    boolean autoImport = true

    /**
     * The configuration for each property
     */
    Map<String, PropertyConfig> columns = [:]

    /**
     * The identity definition
     */
    Property identity = new Identity()

    /**
     * Caching config
     */
    CacheConfig cache

    /**
     * Used to hold the names and directions of the default property to sort by
     */
    SortConfig sort = new SortConfig()

    /**
     * Value used to discriminate entities in table-per-hierarchy inheritance mapping
     */
    DiscriminatorConfig discriminator

    /**
     * Obtains a PropertyConfig object for the given name
     */
    @Override
    PropertyConfig getPropertyConfig(String name) { columns[name] }

    /**
     * The batch size to use for lazy loading
     */
    Integer batchSize

    /**
     * Whether to use dynamically created update queries, at the cost of some performance
     */
    boolean dynamicUpdate = false

    /**
     * Whether to use dynamically created insert queries, at the cost of some performance
     */
    boolean dynamicInsert = false

    /**
     * DDL comment.
     */
    String comment

    boolean isTablePerConcreteClass() {
        return tablePerConcreteClass
    }

    void setTablePerConcreteClass(boolean tablePerConcreteClass) {
        this.tablePerHierarchy = !tablePerConcreteClass
        this.tablePerConcreteClass = tablePerConcreteClass
    }

    @Override
    Map<String, PropertyConfig> getPropertyConfigs() {
        return columns
    }
    /**
     * Define the table name
     * @param name The table name
     * @return This mapping
     */
    Mapping table(String name) {
        this.table.name = name
        return this
    }

    /**
     * Define the table config
     *
     * @param tableConfig The table config
     * @return This mapping
     */
    Mapping table(@DelegatesTo(Table) Closure tableConfig) {
        Table.configureExisting(table, tableConfig)
        return this
    }

    /**
     * Define the table config
     *
     * @param tableConfig The table config
     * @return This mapping
     */
    Mapping table(Map tableConfig) {
        Table.configureExisting(table, tableConfig)
        return this
    }
    /**
     * Define the identity config
     * @param identityConfig The id config
     * @return This mapping
     */
    @Override
    Mapping id(Map identityConfig) {
        if (identity instanceof Identity) {
            Map config = new LinkedHashMap(identityConfig)
            Object length = config.remove('length')
            Identity.configureExisting((Identity) identity, config)
            if (length instanceof Number && ((Number) length).intValue() > 0) {
                // kept until the mapping closure ends, when the name of the identifier is final: its declarations come in any order
                identityLength = ((Number) length).intValue()
            }
        }
        return this
    }

    /**
     * The length that {@code id length: n} gave the identifier column, applied by {@link #sizeIdentityColumn()} when the mapping closure ends.
     */
    private Integer identityLength

    /**
     * Gives the column of the identifier the length that {@code id length: n} asked for. It runs when the mapping closure has ended, so
     * the column is the one of the final name of the identifier, whatever order its declarations came in. The column starts from the
     * wildcard defaults as they are now, as that of every other property does, so the id keeps the SQL type they give. A column that a
     * declaration of the identifier made is sized where it is, unless that declaration sets its own length; it is sized on a copy of the
     * property, since the property may be shared with another one.
     */
    @PackageScope
    void sizeIdentityColumn() {
        if (identityLength == null) {
            return
        }
        String name = identity instanceof Identity ? (((Identity) identity).name ?: 'id') : null
        if (sizedIdentityName != null && sizedIdentityName != name) {
            // the identifier has another name since, or is composite: the property made for the earlier name goes
            releaseSizedIdentity(sizedIdentityName)
        }
        if (lengthedName != null && lengthedName != name) {
            releaseLengthedColumn()
        }
        if (name == null) {
            return
        }
        PropertyConfig pc = columns[name]
        if (pc != null && pc.is(sizedIdentity)) {
            // made here earlier: it starts again from the wildcard defaults, which a later mapping may have declared
            releaseSizedIdentity(name)
            pc = null
        }
        if (pc == null) {
            pc = getOrInitializePropertyConfig(name)
            columns[name] = pc
            pc.column(length: identityLength)
            sizedIdentity = pc
            sizedIdentityName = name
            return
        }
        ColumnConfig column = pc.columns.isEmpty() ? null : pc.columns[0]
        boolean ours = column != null && column.is(lengthedColumn) && column.length == lengthedValue
        if (column == null || column.length <= 0 || ours) {
            // a length that the declaration of the column sets itself stays (a column length that is not set is -1), and the length
            // this method gave it is not one the declaration set: the last length given to the identifier replaces it
            int original = ours ? lengthedOriginal : (column == null ? -1 : column.length)
            pc = (PropertyConfig) pc.clone()
            columns[name] = pc
            if (pc.columns.isEmpty()) {
                syntheticColumn = new ColumnConfig()
                pc.columns << syntheticColumn
            }
            else if (!ours) {
                syntheticColumn = null
            }
            column = pc.columns[0]
            column.length = identityLength
            lengthedColumn = column
            lengthedValue = identityLength
            lengthedOriginal = original
            lengthedName = name
        }
    }

    /**
     * The property of the identifier that {@link #sizeIdentityColumn()} made, and the name it made it under, while the application
     * has not declared that property itself: a later declaration of the identifier's name moves it.
     */
    private PropertyConfig sizedIdentity
    private String sizedIdentityName

    /**
     * The column of a declaration of the identifier that {@link #sizeIdentityColumn()} gave a length, that length, the length the column
     * had before, the name of the property, and the column that was added because the declaration had none: while the column still has
     * that length, the application has not set a length of its own, so a later {@code id length: n} replaces it.
     */
    private ColumnConfig lengthedColumn
    private int lengthedValue
    private int lengthedOriginal
    private String lengthedName
    private ColumnConfig syntheticColumn

    /**
     * The application declares a property, which makes it its own, whatever {@link #sizeIdentityColumn()} made under that name: the
     * property it made goes, so the declaration starts from the wildcard defaults, and the column it sized is the application's.
     */
    @PackageScope
    void declared(String name) {
        if (name == sizedIdentityName) {
            releaseSizedIdentity(name)
        }
        if (name == lengthedName) {
            PropertyConfig pc = columns[name]
            if (pc != null && pc.columns.size() == 1 && pc.columns[0].is(syntheticColumn)) {
                // the column was added only to hold the length: the declaration brings its own, and the length reaches it when the closure ends
                pc.columns.clear()
            }
            lengthedColumn = null
            lengthedName = null
            syntheticColumn = null
        }
    }

    private void releaseSizedIdentity(String name) {
        if (columns[name].is(sizedIdentity)) {
            columns.remove(name)
        }
        sizedIdentity = null
        sizedIdentityName = null
    }

    private void releaseLengthedColumn() {
        PropertyConfig pc = columns[lengthedName]
        if (pc != null && lengthedColumn != null && lengthedColumn.length == lengthedValue) {
            if (syntheticColumn != null) {
                pc.columns.remove(syntheticColumn)
            }
            else {
                lengthedColumn.length = lengthedOriginal
            }
        }
        lengthedColumn = null
        lengthedName = null
        syntheticColumn = null
    }

    /**
     * Define the identity config
     * @param identityConfig The id config
     * @return This mapping
     */
    @Override
    Mapping id(@DelegatesTo(Identity) Closure identityConfig) {
        if (identity instanceof Identity) {
            Identity.configureExisting((Identity) identity, identityConfig)
        }
        return this
    }

    /**
     * Define the identity config
     * @param identityConfig The id config
     * @return This mapping
     */

    Mapping id(CompositeIdentity compositeIdentity) {
        this.identity = compositeIdentity
        return this
    }

    /**
     * Define the cache config
     * @param cacheConfig The cache config
     * @return This mapping
     */
    Mapping cache(@DelegatesTo(CacheConfig) Closure cacheConfig) {
        if (this.cache == null) {
            this.cache = new CacheConfig()
        }
        CacheConfig.configureExisting(cache, cacheConfig)
        return this
    }

    /**
     * Define the cache config
     * @param cacheConfig The cache config
     * @return This mapping
     */
    Mapping cache(Map cacheConfig) {
        if (this.cache == null) {
            this.cache = new CacheConfig()
        }
        CacheConfig.configureExisting(cache, cacheConfig)
        return this
    }

    /**
     * Define the cache config
     * @param cacheConfig The cache config
     * @return This mapping
     */
    Mapping cache(String usage) {
        if (this.cache == null) {
            this.cache = new CacheConfig()
        }
        this.cache.usage = usage
        this.cache.enabled = true
        return this
    }

    /**
     * Configures sorting
     * @param name The name
     * @param direction The direction
     * @return This mapping
     */
    Mapping sort(String name, String direction) {
        if (name && direction) {
            this.sort.name = name
            this.sort.direction = direction
        }
        return this
    }

    /**
     * Configures sorting
     * @param name The name
     * @param direction The direction
     * @return This mapping
     */
    Mapping sort(Map nameAndDirections) {
        if (nameAndDirections) {
            this.sort.namesAndDirections = nameAndDirections
        }
        return this
    }

    /**
     * Configures the discriminator
     * @param discriminatorDef The discriminator
     * @return This mapping
     */
    Mapping discriminator(@DelegatesTo(DiscriminatorConfig) Closure discriminatorDef) {
        if (discriminator == null) {
            discriminator = new DiscriminatorConfig()
        }
        discriminatorDef.setDelegate(discriminator)
        discriminatorDef.setResolveStrategy(Closure.DELEGATE_ONLY)
        discriminatorDef.call()
        return this
    }

    /**
     * Configures the discriminator
     * @param the discriminator value
     * @return This mapping
     */
    Mapping discriminator(String value) {
        if (discriminator == null) {
            discriminator = new DiscriminatorConfig()
        }
        discriminator.value = value
        return this
    }

    /**
     * Configures the discriminator
     * @param discriminatorDef The discriminator
     * @return This mapping
     */
    Mapping discriminator(Map args) {
        if (args != null) {
            if (discriminator == null) {
                discriminator = new DiscriminatorConfig()
            }

            String value = args.remove('value')?.toString()
            discriminator.value = value
            if (args.column instanceof String) {
                discriminator.column = new ColumnConfig(name: args.column.toString())
            }
            else if (args.column instanceof Map) {
                ColumnConfig config = new ColumnConfig()
                DataBinder dataBinder = new DataBinder(config)
                dataBinder.bind(new MutablePropertyValues((Map) args.column))
                discriminator.column = config
            }
            discriminator.type(args.remove('type'))
            if (args.containsKey('insert')) {
                discriminator.insertable(args.remove('insert') as Boolean)
            }
            if (args.containsKey('insertable')) {
                discriminator.insertable(args.remove('insertable') as Boolean)
            }
            discriminator.formula(args.remove('formula')?.toString())
        }
        return this
    }

    /**
     * Define a new composite id
     * @param propertyNames
     * @return
     */
    CompositeIdentity composite(String...propertyNames) {
        identity = new CompositeIdentity(propertyNames: propertyNames)
        return (CompositeIdentity) identity
    }

    /**
     * <p>Configures whether to use versioning for optimistic locking
     * <code> { version false }
     *
     * @param isVersioned True if a version property should be configured
     */
    @CompileStatic
    Mapping version(boolean isVersioned) {
        versioned = isVersioned
        return this
    }

    /**
     * <p>Configures the name of the version column
     * <code> { version 'foo' }
     *
     * @param isVersioned True if a version property should be configured
     */
    @CompileStatic
    @Override
    Mapping version(Map versionConfig) {
        PropertyConfig pc = getOrInitializePropertyConfig(GormProperties.VERSION)
        PropertyConfig.configureExisting(pc, versionConfig)
        return this
    }

    /**
     * <p>Configures the name of the version column
     * <code> { version 'foo' }
     *
     * @param isVersioned True if a version property should be configured
     */
    @CompileStatic
    Mapping version(String versionColumn) {
        PropertyConfig pc = getOrInitializePropertyConfig(GormProperties.VERSION)
        pc.columns << new ColumnConfig(name: versionColumn)
        return this
    }

    /**
     * Configure a property
     * @param name The name of the property
     * @param propertyConfig The property config
     * @return This mapping
     */
    @Override
    Mapping property(String name, @DelegatesTo(PropertyConfig) Closure propertyConfig) {
        PropertyConfig pc = getOrInitializePropertyConfig(name)
        PropertyConfig.configureExisting(pc, propertyConfig)
        return this
    }

    /**
     * Configure a property
     * @param name The name of the property
     * @param propertyConfig The property config
     * @return This mapping
     */
    @Override
    Mapping property(String name, Map propertyConfig) {
        PropertyConfig pc = getOrInitializePropertyConfig(name)
        PropertyConfig.configureExisting(pc, propertyConfig)
        return this
    }

    /**
     * Configure a new property
     * @param name The name of the property
     * @param propertyConfig The property config
     * @return This mapping
     */
    @Override
    PropertyConfig property(@DelegatesTo(PropertyConfig) Closure propertyConfig) {
        if (columns.containsKey('*')) {
            PropertyConfig cloned = cloneGlobalConstraint()
            return PropertyConfig.configureExisting(cloned, propertyConfig)
        }
        else {
            return PropertyConfig.configureNew(propertyConfig)
        }
    }

    /**
     * Configure the version
     *
     * @param versionConfig The version config
     * @return This entity
     */
    @Override
    Entity version(@DelegatesTo(PropertyConfig) Closure versionConfig) {
        return super.version(versionConfig)
    }
    /**
     * Configure a new property
     * @param name The name of the property
     * @param propertyConfig The property config
     * @return This mapping
     */
    @Override
    PropertyConfig property(Map propertyConfig) {
        if (columns.containsKey('*')) {
            // apply global constraints constraints
            PropertyConfig cloned = cloneGlobalConstraint()
            return PropertyConfig.configureExisting(cloned, propertyConfig)
        }
        else {
            return PropertyConfig.configureNew(propertyConfig)
        }
    }

    /**
     * Configures a new Mapping instance
     *
     * @param config The configuration
     * @return The new instance
     */
    static Mapping configureNew(@DelegatesTo(Mapping) Closure config) {
        Mapping property = new Mapping()
        return configureExisting(property, config)
    }

    /**
     * Configures an existing Mapping instance
     *
     * @param config The configuration
     * @return The new instance
     */
    static Mapping configureExisting(Mapping mapping, Map config) {
        DataBinder dataBinder = new DataBinder(mapping)
        dataBinder.bind(new MutablePropertyValues(config))

        return mapping
    }

    /**
     * Configures an existing Mapping instance
     *
     * @param config The configuration
     * @return The new instance
     */
    static Mapping configureExisting(Mapping mapping, @DelegatesTo(Mapping) Closure config) {
        config.setDelegate(mapping)
        config.setResolveStrategy(Closure.DELEGATE_ONLY)
        config.call()
        // every declaration of the identifier is in, so its name is final: the length that id length: n asked for goes on that column
        mapping.sizeIdentityColumn()
        return mapping
    }

    @Override
    def propertyMissing(String name, Object val) {
        if (val instanceof Closure) {
            property(name, (Closure) val)
        }
        else if (val instanceof PropertyConfig) {
            declared(name)
            columns[name] = ((PropertyConfig) val)
        }
        else {
            throw new MissingPropertyException(name, Mapping)
        }
    }

    @CompileDynamic
    @Override
    def methodMissing(String name, Object args) {
        if (args && args.getClass().isArray()) {
            if (args[0] instanceof Closure) {
                property(name, (Closure) args[0])
            }
            else if (args[0] instanceof PropertyConfig) {
                declared(name)
                columns[name] = (PropertyConfig) args[0]
            }
            else if (args[0] instanceof Map) {
                PropertyConfig property = getOrInitializePropertyConfig(name)
                Map namedArgs = (Map) args[0]
                if (args[-1] instanceof Closure) {
                    PropertyConfig.configureExisting(
                            property,
                            ((Closure) args[-1])
                    )

                }
                PropertyConfig.configureExisting(property, namedArgs)
            }
            else {
                throw new MissingMethodException(name, getClass(), args)
            }
        }
        else {
            throw new MissingMethodException(name, getClass(), args)
        }
    }

    @Override
    protected PropertyConfig getOrInitializePropertyConfig(String name) {
        PropertyConfig pc = columns[name]
        if (pc != null) {
            declared(name)
            pc = columns[name]
        }
        if (pc == null && columns.containsKey('*')) {
            // apply global constraints constraints
            PropertyConfig globalConstraints = columns.get('*')
            if (globalConstraints != null) {
                pc = (PropertyConfig) globalConstraints.clone()
                if (pc.columns.size() == 1) {
                    pc.firstColumnIsColumnCopy = true
                }
            }
        }
        else {
            pc = columns[name]
        }
        if (pc == null) {
            pc = new PropertyConfig()
            columns[name] = pc
        }
        return pc
    }

    @Override
    protected PropertyConfig cloneGlobalConstraint() {
        // apply global constraints constraints
        PropertyConfig globalConstraints = columns.get('*')
        PropertyConfig cloned = (PropertyConfig) globalConstraints.clone()
        if (cloned.columns.size() == 1) {
            cloned.firstColumnIsColumnCopy = true
        }
        cloned
    }
}
