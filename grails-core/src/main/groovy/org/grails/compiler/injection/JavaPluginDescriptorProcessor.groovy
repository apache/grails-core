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

import java.util.regex.Pattern

import javax.annotation.processing.AbstractProcessor
import javax.annotation.processing.RoundEnvironment
import javax.annotation.processing.SupportedAnnotationTypes
import javax.annotation.processing.SupportedOptions
import javax.lang.model.SourceVersion
import javax.lang.model.element.AnnotationMirror
import javax.lang.model.element.AnnotationValue
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeMirror
import javax.tools.Diagnostic
import javax.tools.FileObject
import javax.tools.StandardLocation

import groovy.transform.CompileStatic

import grails.artefact.Artefact
import grails.plugins.metadata.GrailsPluginDescriptor
import grails.plugins.metadata.PluginDefinition
import grails.util.BuildSettings
import grails.util.Environment
import org.apache.grails.plugin.descriptor.PluginDescriptorWriter
import org.grails.compiler.beans.AutoConfigurationImportsWriter

/**
 * Standard, incremental-safe ({@code aggregating}) Java annotation processor that writes the descriptors
 * of plugins compiled by {@code javac} (or ECJ) solely through {@link javax.annotation.processing.Filer},
 * without private javac hooks or filesystem scanning.
 *
 * <p>An annotated class that is not a concrete {@code grails.plugins.Plugin} subclass is reported as an
 * error, as is a plugin that declares {@code doWithSpring}. Collected {@code @Artefact} classes compiled
 * in the same compilation are recorded in each plugin's {@code plugin.json} subject to
 * {@code pluginExcludes}. The plugin version and optional configuration directory come from the
 * {@code grails.plugin.version} and {@code grails.plugin.configDir} processor options.</p>
 */
@CompileStatic
@SupportedAnnotationTypes(['grails.plugins.metadata.GrailsPluginDescriptor', 'grails.artefact.Artefact'])
@SupportedOptions([
        BuildSettings.PLUGIN_VERSION,
        BuildSettings.PLUGIN_CONFIG_DIR,
        'grails.plugin.stageDescriptors',
        'grails.plugin.autoConfigImports'
])
class JavaPluginDescriptorProcessor extends AbstractProcessor {

    static final String AUTO_CONFIG_IMPORTS_OPTION = 'grails.plugin.autoConfigImports'

    private static final String PLUGIN_CLASS = 'grails.plugins.Plugin'
    private static final String DESCRIPTOR_ANNOTATION = GrailsPluginDescriptor.name
    private static final String ARTEFACT_ANNOTATION = Artefact.name
    private static final List<String> CONFIG_FILE_NAMES = ['plugin.yml', 'plugin.groovy']

    private final Map<String, TypeElement> pluginElements = new LinkedHashMap<>()
    private final Map<String, Map<String, Object>> pluginAttributes = new LinkedHashMap<>()
    private final Map<String, SortedSet<String>> artefactsByType = new TreeMap<>()
    private final List<Element> artefactElements = []
    private boolean hasErrors = false

    @Override
    SourceVersion getSupportedSourceVersion() {
        SourceVersion.latestSupported()
    }

    @Override
    boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        if (!round.processingOver()) {
            collectPlugins(round)
            collectArtefacts(round)
            return false
        }
        if (!hasErrors && !pluginElements.isEmpty()) {
            writeDescriptors()
        }
        false
    }

    private void collectPlugins(RoundEnvironment round) {
        TypeElement pluginBase = processingEnv.elementUtils.getTypeElement(PLUGIN_CLASS)
        TypeMirror pluginType = pluginBase != null ? processingEnv.typeUtils.erasure(pluginBase.asType()) : null
        for (Element element : round.getElementsAnnotatedWith(GrailsPluginDescriptor)) {
            boolean concrete = element.kind == ElementKind.CLASS && !element.modifiers.contains(Modifier.ABSTRACT)
            if (!concrete || pluginType == null || !processingEnv.typeUtils.isAssignable(element.asType(), pluginType)) {
                hasErrors = true
                processingEnv.messager.printMessage(Diagnostic.Kind.ERROR,
                        "${element} is annotated with @GrailsPluginDescriptor, so it must be a concrete subclass of ${PLUGIN_CLASS}".toString(),
                        element)
                continue
            }
            TypeElement type = (TypeElement) element
            boolean invalidHook = false
            for (TypeElement declaring = type; declaring != null && !declaring.qualifiedName.contentEquals(PLUGIN_CLASS);
                    declaring = superclassOf(declaring)) {
                for (Element member : declaring.enclosedElements) {
                    if (member.kind == ElementKind.METHOD) {
                        String methodName = member.simpleName.toString()
                        ExecutableElement executable = (ExecutableElement) member
                        if (methodName == PluginDescriptorTransformation.REMOVED_BEAN_HOOK) {
                            hasErrors = true
                            invalidHook = true
                            processingEnv.messager.printMessage(Diagnostic.Kind.ERROR,
                                    PluginDescriptorTransformation.removedBeanHookMessage(type.qualifiedName.toString()),
                                    declaring.is(type) ? member : type)
                        }
                        else if (methodName == PluginDescriptorTransformation.REMOVED_DYNAMIC_METHODS_HOOK &&
                                executable.parameters.isEmpty()) {
                            hasErrors = true
                            invalidHook = true
                            processingEnv.messager.printMessage(Diagnostic.Kind.ERROR,
                                    PluginDescriptorTransformation.removedDynamicMethodsHookMessage(type.qualifiedName.toString()),
                                    declaring.is(type) ? member : type)
                        }
                        else if (PluginDescriptorTransformation.REMOVED_MAP_LIFECYCLE_HOOKS.containsKey(methodName) &&
                                executable.parameters.size() == 1 &&
                                processingEnv.typeUtils.erasure(executable.parameters[0].asType()).toString() == Map.name) {
                            hasErrors = true
                            invalidHook = true
                            processingEnv.messager.printMessage(Diagnostic.Kind.ERROR,
                                    PluginDescriptorTransformation.removedMapLifecycleHookMessage(
                                            type.qualifiedName.toString(), methodName,
                                            PluginDescriptorTransformation.REMOVED_MAP_LIFECYCLE_HOOKS.get(methodName)),
                                    declaring.is(type) ? member : type)
                        }
                    }
                    else if (member.kind == ElementKind.FIELD &&
                            PluginDescriptorTransformation.REMOVED_METADATA_PROPERTIES.contains(member.simpleName.toString())) {
                        hasErrors = true
                        invalidHook = true
                        processingEnv.messager.printMessage(Diagnostic.Kind.ERROR,
                                PluginDescriptorTransformation.removedMetadataPropertyMessage(
                                        type.qualifiedName.toString(), member.simpleName.toString()),
                                declaring.is(type) ? member : type)
                    }
                }
            }
            if (invalidHook) {
                continue
            }
            boolean invalidCondition = false
            for (AnnotationMirror annotationMirror : type.annotationMirrors) {
                TypeElement annotationType = (TypeElement) annotationMirror.annotationType.asElement()
                String annotationName = annotationType.qualifiedName.toString()
                if (PluginDescriptorTransformation.UNSUPPORTED_BEAN_CONDITIONS.contains(annotationName)) {
                    hasErrors = true
                    invalidCondition = true
                    processingEnv.messager.printMessage(Diagnostic.Kind.ERROR,
                            PluginDescriptorTransformation.unsupportedBeanConditionMessage(type.qualifiedName.toString(), annotationName),
                            type, annotationMirror)
                }
            }
            if (invalidCondition) {
                continue
            }
            String binaryName = processingEnv.elementUtils.getBinaryName(type).toString()
            AnnotationMirror mirror = findAnnotation(type, DESCRIPTOR_ANNOTATION)
            if (mirror != null) {
                pluginElements.put(binaryName, type)
                pluginAttributes.put(binaryName, extractDescriptorAttributes(mirror))
            }
        }
    }

    private void collectArtefacts(RoundEnvironment round) {
        for (Element element : round.getElementsAnnotatedWith(Artefact)) {
            if (element.kind != ElementKind.CLASS || element.modifiers.contains(Modifier.ABSTRACT)) {
                continue
            }
            TypeElement type = (TypeElement) element
            if (!type.typeParameters.isEmpty()) {
                continue
            }
            String binaryName = processingEnv.elementUtils.getBinaryName(type).toString()
            if (binaryName.contains('$') || findAnnotation(type, DESCRIPTOR_ANNOTATION) != null) {
                continue
            }
            AnnotationMirror mirror = findAnnotation(type, ARTEFACT_ANNOTATION)
            String artefactType = mirror != null ? extractStringMember(mirror, 'value') : null
            if (artefactType) {
                artefactsByType.computeIfAbsent(artefactType) { new TreeSet<String>() }.add(binaryName)
                artefactElements.add(type)
            }
        }
    }

    private void writeDescriptors() {
        String version = processingEnv.options.get(BuildSettings.PLUGIN_VERSION)?.trim() ?: null
        String grailsVersion = Environment.grailsVersion
        String defaultGrailsVersion = PluginDefinition.defaultGrailsVersionRange(grailsVersion)

        Map<String, PluginDefinition> byName = new TreeMap<>()
        List<String> sortedPluginClasses = new ArrayList<>(pluginElements.keySet())
        Collections.sort(sortedPluginClasses)

        for (String className : sortedPluginClasses) {
            TypeElement type = pluginElements.get(className)
            Map<String, Object> attrs = pluginAttributes.get(className)
            List<String> excludes = (List<String>) attrs.get('pluginExcludes') ?: List.<String>of()
            List<String> basePackages = (List<String>) attrs.get('basePackages') ?: List.<String>of()
            Map<String, List<String>> includedArtefacts = new TreeMap<>()
            artefactsByType.each { String artefactType, SortedSet<String> names ->
                List<String> included = names.findAll { String name ->
                    PluginDescriptorWriter.matchesBasePackages(name, basePackages) &&
                            !PluginDescriptorWriter.isExcluded(name, excludes)
                }.toList()
                if (included) {
                    includedArtefacts.put(artefactType, included)
                }
            }
            PluginDefinition definition
            try {
                definition = PluginDefinition.fromDeclaration(className, attrs, version, grailsVersion, defaultGrailsVersion, includedArtefacts)
            }
            catch (IllegalArgumentException e) {
                hasErrors = true
                processingEnv.messager.printMessage(Diagnostic.Kind.ERROR, e.message, type)
                continue
            }
            PluginDefinition previous = byName.putIfAbsent(definition.pluginName, definition)
            if (previous != null) {
                hasErrors = true
                processingEnv.messager.printMessage(Diagnostic.Kind.ERROR,
                        "Duplicate Grails plugin name '${definition.pluginName}' declared by ${previous.pluginClass} and ${definition.pluginClass}".toString(),
                        type)
            }
        }

        if (hasErrors || byName.isEmpty()) {
            return
        }

        List<Element> allOrigins = new ArrayList<>(pluginElements.values())
        allOrigins.addAll(artefactElements)
        Element[] originArray = allOrigins.toArray(new Element[0])

        // Mixed source sets publish one index from the last compiler. Keep javac's resolved
        // descriptors in its tracked generated sources until the Groovy task merges them.
        boolean stage = processingEnv.options.containsKey('grails.plugin.stageDescriptors')
        StandardLocation destination = stage ? StandardLocation.SOURCE_OUTPUT : StandardLocation.CLASS_OUTPUT
        List<File> configFiles = configFiles()
        try {
            for (PluginDefinition definition : byName.values()) {
                String prefix = PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + definition.pluginName + '/'
                FileObject propsResource = processingEnv.filer.createResource(
                        destination, '', prefix + PluginDescriptorWriter.PLUGIN_JSON_FILE, originArray)
                propsResource.openWriter().withCloseable { Writer writer ->
                    definition.write(writer)
                }
                for (File configFile : configFiles) {
                    if (configFile.isFile()) {
                        FileObject configResource = processingEnv.filer.createResource(
                                destination, '', prefix + configFile.name, originArray)
                        configResource.openOutputStream().withCloseable { OutputStream out ->
                            out.write(configFile.bytes)
                        }
                    }
                }
            }

            List<String> names = byName.values()*.pluginName
            FileObject importsResource = processingEnv.filer.createResource(
                    destination, '', PluginDescriptorWriter.PLUGINS_IMPORTS_PATH, originArray)
            importsResource.openWriter().withCloseable { Writer writer ->
                writer.write(([PluginDescriptorWriter.GENERATED_HEADER] + names).join('\n') + '\n')
            }

            SortedSet<String> autoConfigs = new TreeSet<>()
            for (PluginDefinition definition : byName.values()) {
                autoConfigs.addAll(definition.autoConfigurations)
            }
            if (!stage && !autoConfigs.isEmpty() && !hasHandAuthoredAutoConfigImports()) {
                FileObject autoConfigResource = processingEnv.filer.createResource(
                        destination, '', AutoConfigurationImportsWriter.IMPORTS_LOCATION, originArray)
                autoConfigResource.openWriter().withCloseable { Writer writer ->
                    writer.write(autoConfigs.join('\n') + '\n')
                }
            }
        }
        catch (IOException e) {
            processingEnv.messager.printMessage(Diagnostic.Kind.ERROR,
                    "Failed to write Grails plugin descriptors: ${e.message}".toString())
        }
    }

    private boolean hasHandAuthoredAutoConfigImports() {
        String configured = processingEnv.options.get(AUTO_CONFIG_IMPORTS_OPTION)?.trim()
        if (configured) {
            for (String entry : configured.split(Pattern.quote(File.pathSeparator))) {
                String path = entry.trim()
                if (!path) {
                    continue
                }
                File candidate = new File(path)
                if (candidate.isFile() ||
                        (candidate.isDirectory() && new File(candidate, AutoConfigurationImportsWriter.IMPORTS_LOCATION).isFile())) {
                    return true
                }
            }
            return false
        }
        String baseDir = System.getProperty('base.dir')
        if (baseDir) {
            File handAuthored = new File(baseDir, 'src/main/resources/' + AutoConfigurationImportsWriter.IMPORTS_LOCATION)
            if (handAuthored.isFile()) {
                return true
            }
        }
        false
    }

    private List<File> configFiles() {
        String configDir = processingEnv.options.get(BuildSettings.PLUGIN_CONFIG_DIR)?.trim()
        configDir ? CONFIG_FILE_NAMES.collect { String name -> new File(configDir, name) } : List.<File>of()
    }

    private TypeElement superclassOf(TypeElement type) {
        TypeMirror superclass = type.superclass
        superclass instanceof DeclaredType ? (TypeElement) ((DeclaredType) superclass).asElement() : null
    }

    private static AnnotationMirror findAnnotation(TypeElement type, String annotationName) {
        for (AnnotationMirror mirror : type.annotationMirrors) {
            Element element = mirror.annotationType.asElement()
            if (element instanceof TypeElement && ((TypeElement) element).qualifiedName.contentEquals(annotationName)) {
                return mirror
            }
        }
        null
    }

    private static String extractStringMember(AnnotationMirror mirror, String memberName) {
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry : mirror.elementValues.entrySet()) {
            if (entry.key.simpleName.contentEquals(memberName)) {
                Object value = entry.value.value
                return value instanceof String ? (String) value : null
            }
        }
        null
    }

    private Map<String, Object> extractDescriptorAttributes(AnnotationMirror mirror) {
        Map<String, Object> attributes = new LinkedHashMap<>()
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry : mirror.elementValues.entrySet()) {
            String key = entry.key.simpleName.toString()
            Object raw = entry.value.value
            if (raw instanceof List) {
                List<String> values = []
                for (Object item : (List) raw) {
                    Object unwrapped = item instanceof AnnotationValue ? ((AnnotationValue) item).value : item
                    String text = convertValue(unwrapped)
                    if (text?.trim()) {
                        values.add(text.trim())
                    }
                }
                attributes.put(key, values)
            }
            else {
                String text = convertValue(raw)
                if (text != null) {
                    attributes.put(key, text)
                }
            }
        }
        attributes
    }

    private String convertValue(Object value) {
        if (value instanceof TypeMirror) {
            TypeMirror erased = processingEnv.typeUtils.erasure((TypeMirror) value)
            if (erased instanceof DeclaredType) {
                Element el = ((DeclaredType) erased).asElement()
                if (el instanceof TypeElement) {
                    return processingEnv.elementUtils.getBinaryName((TypeElement) el).toString()
                }
            }
            return erased.toString()
        }
        value?.toString()
    }
}
