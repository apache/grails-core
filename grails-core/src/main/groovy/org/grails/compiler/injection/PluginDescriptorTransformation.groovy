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
package org.grails.compiler.injection

import groovy.transform.CompilationUnitAware
import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.FieldNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.PropertyNode
import org.codehaus.groovy.ast.expr.ClassExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.Phases
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.syntax.SyntaxException
import org.codehaus.groovy.transform.ASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation

import grails.plugins.metadata.GrailsPluginDescriptor
import org.apache.grails.plugin.descriptor.PluginDescriptorWriter
import org.grails.compiler.beans.AutoConfigurationImportsWriter

/**
 * Writes the descriptors of the plugins a Groovy compilation produces, beside its classes, once the
 * compilation has written them. A plugin is a concrete {@code grails.plugins.Plugin} subclass annotated
 * with {@link GrailsPluginDescriptor}; an annotated class that is not one fails the compilation, as does a
 * plugin that declares {@code doWithSpring}, a hook plugins no longer have. The auto-configuration a
 * plugin's {@code beans} block compiles onto is ordered as the plugins are, by
 * {@link PluginAutoConfigurationOrder}.
 *
 * @see CompilerPluginDescriptors
 */
@CompileStatic
@GroovyASTTransformation
class PluginDescriptorTransformation implements ASTTransformation, CompilationUnitAware {

    private static final ClassNode DESCRIPTOR = ClassHelper.make(GrailsPluginDescriptor)
    private static final String PLUGIN_CLASS = 'grails.plugins.Plugin'
    static final String REMOVED_BEAN_HOOK = 'doWithSpring'
    static final String REMOVED_DYNAMIC_METHODS_HOOK = 'doWithDynamicMethods'
    static final Map<String, String> REMOVED_MAP_LIFECYCLE_HOOKS = Map.of(
            'onChange', 'grails.plugins.event.ResourceChangeEvent',
            'onConfigChange', 'grails.plugins.event.ConfigChangeEvent',
            'onStartup', 'grails.plugins.event.PluginStartupEvent',
            'onShutdown', 'grails.plugins.event.PluginShutdownEvent'
    )
    static final Set<String> REMOVED_METADATA_PROPERTIES = Set.of(
            'loadAfter', 'loadBefore', 'dependsOn', 'environments', 'enabled',
            'pluginExcludes', 'watchedResources', 'evict', 'observe', 'providedArtefacts'
    )
    static final Set<String> UNSUPPORTED_BEAN_CONDITIONS = Set.of(
            'org.springframework.boot.autoconfigure.condition.ConditionalOnBean',
            'org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean',
            'org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate'
    )

    /**
     * The error a plugin declaring {@code doWithSpring} fails with: a plugin has no such hook, so the
     * method would never be called and the beans it declares would be missing.
     */
    static String removedBeanHookMessage(String pluginClassName) {
        "${pluginClassName} declares ${REMOVED_BEAN_HOOK}, which a plugin no longer has: nothing would call it. " +
                'Register the beans from beanRegistrar() or a beans block instead; see "Hooking into Runtime ' +
                'Configuration" in the Grails guide'.toString()
    }

    static String removedDynamicMethodsHookMessage(String pluginClassName) {
        "${pluginClassName} declares ${REMOVED_DYNAMIC_METHODS_HOOK}(), which was removed in Grails 10: " +
                'nothing would call it. Move dynamic method setup into doWithApplicationContext()'.toString()
    }

    static String removedMapLifecycleHookMessage(String pluginClassName, String methodName, String eventType) {
        "${pluginClassName} declares ${methodName}(Map), which was removed in Grails 10: nothing would call it. " +
                "Override ${methodName}(${eventType}) instead".toString()
    }

    static String removedMetadataPropertyMessage(String pluginClassName, String propertyName) {
        "${pluginClassName} declares property '${propertyName}', which is no longer read from the Plugin class " +
                'in Grails 10. Declare plugin metadata on @GrailsPluginDescriptor (or use @Conditional* annotations ' +
                'for environment/conditional activation)'.toString()
    }

    /**
     * The error a plugin declaring a bean-level {@code @Conditional*} annotation fails with: plugin discovery
     * evaluates conditions before the bean factory is populated.
     */
    static String unsupportedBeanConditionMessage(String pluginClassName, String annotationName) {
        String simpleName = annotationName.substring(annotationName.lastIndexOf('.') + 1)
        "${pluginClassName} declares @${simpleName}, which cannot be evaluated on a Plugin class because " +
                'plugin discovery runs before the bean factory is populated. Move bean-level @Conditional ' +
                'annotations to the plugin\'s beans block or @AutoConfiguration class'.toString()
    }

    CompilationUnit compilationUnit
    private final Set<File> scheduled = []

    @Override
    void visit(ASTNode[] nodes, SourceUnit source) {
        File target = source.configuration.targetDirectory
        if (source.class.name == 'org.codehaus.jdt.groovy.control.EclipseSourceUnit') {
            target = GroovyEclipseCompilationHelper.resolveEclipseCompilationTargetDirectory(source)
        }
        boolean declaresPlugin = false
        for (ClassNode type : source.AST.classes) {
            if (type.getAnnotations(DESCRIPTOR).empty) {
                continue
            }
            if (type.abstract || type.interface || !GrailsASTUtils.isSubclassOf(type, PLUGIN_CLASS)) {
                if (target != null) {
                    source.addErrorAndContinue(new SyntaxException(
                            "${type.name} is annotated with @GrailsPluginDescriptor, so it must be a concrete " +
                                    "subclass of ${PLUGIN_CLASS}".toString(), type.lineNumber, type.columnNumber))
                }
                continue
            }
            // whether or not descriptors are written, removed hooks or legacy metadata properties would silently never run
            for (ClassNode declaring = type; declaring != null && declaring.name != PLUGIN_CLASS; declaring = declaring.superClass) {
                for (MethodNode method : declaring.getMethods(REMOVED_BEAN_HOOK)) {
                    ASTNode at = declaring.is(type) ? method : type
                    source.addErrorAndContinue(new SyntaxException(removedBeanHookMessage(type.name), at.lineNumber, at.columnNumber))
                }
                for (MethodNode method : declaring.getMethods(REMOVED_DYNAMIC_METHODS_HOOK)) {
                    if (method.parameters.length == 0) {
                        ASTNode at = declaring.is(type) ? method : type
                        source.addErrorAndContinue(new SyntaxException(removedDynamicMethodsHookMessage(type.name), at.lineNumber, at.columnNumber))
                    }
                }
                REMOVED_MAP_LIFECYCLE_HOOKS.each { String hookName, String eventType ->
                    for (MethodNode method : declaring.getMethods(hookName)) {
                        if (method.parameters.length == 1 && method.parameters[0].type?.name == Map.name) {
                            ASTNode at = declaring.is(type) ? method : type
                            source.addErrorAndContinue(new SyntaxException(
                                    removedMapLifecycleHookMessage(type.name, hookName, eventType),
                                    at.lineNumber, at.columnNumber))
                        }
                    }
                }
                Set<String> reportedMetadataProperties = []
                for (PropertyNode property : declaring.properties) {
                    if (REMOVED_METADATA_PROPERTIES.contains(property.name) && reportedMetadataProperties.add(property.name)) {
                        ASTNode at = declaring.is(type) ? property : type
                        source.addErrorAndContinue(new SyntaxException(
                                removedMetadataPropertyMessage(type.name, property.name),
                                at.lineNumber, at.columnNumber))
                    }
                }
                for (FieldNode field : declaring.fields) {
                    if (!field.synthetic && REMOVED_METADATA_PROPERTIES.contains(field.name) && reportedMetadataProperties.add(field.name)) {
                        ASTNode at = declaring.is(type) ? field : type
                        source.addErrorAndContinue(new SyntaxException(
                                removedMetadataPropertyMessage(type.name, field.name),
                                at.lineNumber, at.columnNumber))
                    }
                }
            }
            declaresPlugin = true
            // once every source unit has created its siblings, so another plugin's is known by then
            // and GrailsBeansASTTransformation has moved any bean-level conditions onto the sibling
            ClassNode plugin = type
            compilationUnit.addPhaseOperation({ SourceUnit unit ->
                if (unit.is(source)) {
                    for (AnnotationNode annotation : plugin.annotations) {
                        String annotationName = annotation.classNode?.name
                        if (annotationName && UNSUPPORTED_BEAN_CONDITIONS.contains(annotationName)) {
                            source.addErrorAndContinue(new SyntaxException(
                                    unsupportedBeanConditionMessage(plugin.name, annotationName),
                                    annotation.lineNumber, annotation.columnNumber))
                        }
                    }
                    PluginAutoConfigurationOrder.apply(plugin, source, compilationUnit)
                    if (target != null) {
                        for (String autoConfigClass : extractAutoConfigurations(plugin)) {
                            AutoConfigurationImportsWriter.register(autoConfigClass, target, source, compilationUnit)
                        }
                    }
                }
            } as CompilationUnit.ISourceUnitOperation, Phases.INSTRUCTION_SELECTION)
        }
        if (target == null) {
            return
        }
        File imports = new File(target, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH)
        if ((declaresPlugin || imports.isFile()) && scheduled.add(target)) {
            compilationUnit.addPhaseOperation({ SourceUnit unit ->
                if (unit.is(source)) {
                    CompilerPluginDescriptors.reconcile(target, null)
                }
            } as CompilationUnit.ISourceUnitOperation, Phases.OUTPUT)
        }
    }

    private static List<String> extractAutoConfigurations(ClassNode plugin) {
        List<String> result = []
        for (AnnotationNode ann : plugin.getAnnotations(DESCRIPTOR)) {
            Expression member = ann.getMember('autoConfigurations')
            if (member instanceof ClassExpression) {
                result.add(((ClassExpression) member).type.name)
            }
            else if (member instanceof ListExpression) {
                for (Expression item : ((ListExpression) member).expressions) {
                    if (item instanceof ClassExpression) {
                        result.add(((ClassExpression) item).type.name)
                    }
                }
            }
        }
        result
    }
}
