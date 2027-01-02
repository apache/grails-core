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
package org.grails.plugins.databasemigration.liquibase

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import org.codehaus.groovy.control.CompilerConfiguration

import liquibase.changelog.ChangeLogParameters
import liquibase.exception.ChangeLogParseException
import liquibase.parser.core.ParsedNode
import liquibase.parser.core.xml.AbstractChangeLogParser
import liquibase.resource.ResourceAccessor

import org.springframework.context.ApplicationContext

import grails.config.ConfigMap
import grails.io.IOUtils

import static org.grails.plugins.databasemigration.PluginConstants.DATA_SOURCE_NAME_KEY

@CompileStatic
class GroovyChangeLogParser extends AbstractChangeLogParser {

    final int priority = PRIORITY_DEFAULT

    ApplicationContext applicationContext

    ConfigMap config

    @Override
    @CompileDynamic
    protected ParsedNode parseToNode(String physicalChangeLogLocation, ChangeLogParameters changeLogParameters, ResourceAccessor resourceAccessor) throws ChangeLogParseException {
        def inputStream = null
        def changeLogText = null
        try {
            def inputStreamList = resourceAccessor.openStreams(null, physicalChangeLogLocation)
            if (inputStreamList == null || inputStreamList.isEmpty()) {
                throw new ChangeLogParseException("Could not find physicalChangeLogLocation: ${physicalChangeLogLocation}")
            }
            inputStream = inputStreamList.first()
            changeLogText = inputStream?.text
        } finally {
            IOUtils.closeQuietly(inputStream)
        }

        CompilerConfiguration compilerConfiguration = new CompilerConfiguration(CompilerConfiguration.DEFAULT)
        if (loadsScriptBaseClass(Thread.currentThread().contextClassLoader)) {
            compilerConfiguration.scriptBaseClass = DatabaseChangeLogScript.name
        }
        if (compilerConfiguration.metaClass.respondsTo(compilerConfiguration, 'setDisabledGlobalASTTransformations')) {
            Set disabled = compilerConfiguration.disabledGlobalASTTransformations ?: []
            disabled << 'org.grails.datastore.gorm.query.transform.GlobalDetachedCriteriaASTTransformation'
            compilerConfiguration.disabledGlobalASTTransformations = disabled
        }

        def changeLogProperties = config.getProperty('changelogProperties', Map) ?: [:]

        try {
            GroovyClassLoader classLoader = new GroovyClassLoader(Thread.currentThread().contextClassLoader, compilerConfiguration, false)
            Script script = new GroovyShell(classLoader, new Binding(changeLogProperties), compilerConfiguration).parse(changeLogText as String)
            script.run()

            setChangeLogProperties(changeLogProperties, changeLogParameters)

            Closure databaseChangeLogBlock = changeLogClosure(script)

            DatabaseChangeLogBuilder builder = new DatabaseChangeLogBuilder()
            builder.dataSourceName = changeLogParameters.getValue(DATA_SOURCE_NAME_KEY, null)
            builder.applicationContext = applicationContext
            buildChangeLog(script, builder, databaseChangeLogBlock)
        } catch (Exception e) {
            throw new ChangeLogParseException(e)
        }
    }

    /**
     * The closure a change log script assigns to {@code databaseChangeLog}, read with a call compiled statically,
     * since linking a dynamic call to the class of each script throws {@link IncompatibleClassChangeError}s.
     */
    private static Closure changeLogClosure(Script script) {
        script.getProperty('databaseChangeLog') as Closure
    }

    /**
     * Builds the change log from its closure, with a script that hands the elements of the change log to the
     * builder while it builds them.
     */
    private static ParsedNode buildChangeLog(Script script, DatabaseChangeLogBuilder builder, Closure databaseChangeLogBlock) {
        DatabaseChangeLogScript changeLogScript = script instanceof DatabaseChangeLogScript ? (DatabaseChangeLogScript) script : null
        changeLogScript?.buildWith(builder)
        try {
            return (ParsedNode) builder.invokeMethod('databaseChangeLog', databaseChangeLogBlock)
        }
        finally {
            changeLogScript?.buildWith(null)
        }
    }

    /**
     * Whether the class loader the change log is compiled with loads this plugin's script base class, as it
     * does unless it cannot see the plugin, in which case the change log is compiled as a plain script.
     */
    private static boolean loadsScriptBaseClass(ClassLoader classLoader) {
        try {
            return classLoader != null && Class.forName(DatabaseChangeLogScript.name, false, classLoader) == DatabaseChangeLogScript
        }
        catch (ClassNotFoundException ignored) {
            return false
        }
    }

    @Override
    boolean supports(String changeLogFile, ResourceAccessor resourceAccessor) {
        changeLogFile.endsWith('.groovy')
    }

    @CompileDynamic
    protected static void setChangeLogProperties(Map changeLogProperties, ChangeLogParameters changeLogParameters) {
        changeLogProperties.each { name, value ->
            String contexts = null
            String labels = null
            String databases = null
            if (value instanceof Map) {
                contexts = value.contexts
                labels = value.labels
                databases = value.databases
                value = value.value
            }
            changeLogParameters.set(name as String, value as String, contexts as String, labels, databases, true, null)
        }
    }
}
