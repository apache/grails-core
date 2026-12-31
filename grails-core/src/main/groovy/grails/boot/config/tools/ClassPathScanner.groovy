/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package grails.boot.config.tools

import java.lang.annotation.Annotation

import groovy.transform.CompileStatic
import groovy.transform.InheritConstructors
import groovy.transform.Memoized
import groovy.util.logging.Slf4j

import org.springframework.asm.AnnotationVisitor
import org.springframework.asm.ClassReader
import org.springframework.asm.ClassVisitor
import org.springframework.asm.Opcodes
import org.springframework.asm.Type
import org.springframework.core.annotation.AnnotationFilter
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.Resource
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.core.io.support.ResourcePatternResolver
import org.springframework.util.ClassUtils

import grails.config.Settings
import grails.io.IOUtils

/**
 * Used to scan for classes on the classpath in the most efficient manner possible.
 *
 * WARNING: Classpath scanning can be expensive! Use with care.
 *
 * @author Graeme Rocher
 * @since 3.1.12
 */
@Slf4j
@CompileStatic
class ClassPathScanner {

    private static final List DEFAULT_IGNORED_ROOT_PACKAGES = ['com', 'org', 'net', 'co', 'java', 'javax', 'jakarta', 'groovy']

    /**
     * Scans for classes relative to the given class
     *
     * @param applicationClass The class, usually the Application class
     *
     * @return A set of classes
     */
    Set<Class> scan(Class applicationClass) {
        return scan(applicationClass, [applicationClass.package.name])
    }

    /**
     * Scans for classes relative to the given class
     *
     * @param applicationClass The class, usually the Application class
     * @param annotationFilter The annotation to filter by
     *
     * @return A set of classes
     */
    Set<Class> scan(Class applicationClass, Class<? extends Annotation> annotationFilter) {
        return scan(applicationClass, [applicationClass.package.name], annotationFilter)
    }

    /**
     * Scans for classes relative to the given class
     *
     * @param applicationClass The class, usually the Application class
     * @param annotationFilter The annotation to filter by
     *
     * @return A set of classes
     */
    Set<Class> scan(Class applicationClass, Closure<Boolean> annotationFilter) {
        return scan(applicationClass, [applicationClass.package.name], annotationFilter)
    }
    /**
     * Scans for classes relative to the given class
     *
     * @param applicationClass The class, usually the Application class
     * @param packageNames The package names to scan
     * @param annotationFilter The annotation to filter by
     *
     * @return A set of classes
     */
    Set<Class> scan(Class applicationClass, Collection<String> packageNames, Class<? extends Annotation> annotationFilter) {
        ResourcePatternResolver resourcePatternResolver = new GrailsClasspathIgnoringResourceResolver(applicationClass)

        return scan(applicationClass.getClassLoader(), resourcePatternResolver, packageNames, { String annotation ->
            annotationFilter.name == annotation
        })
    }

    /**
     * Scans for classes relative to the given class
     *
     * @param applicationClass The class, usually the Application class
     * @param packageNames The package names to scan
     * @return A set of classes
     */
    Set<Class> scan(Class applicationClass, Collection<String> packageNames, Closure<Boolean> annotationFilter = { String annotation -> annotation.startsWith('grails.') }) {
        ResourcePatternResolver resourcePatternResolver = new GrailsClasspathIgnoringResourceResolver(applicationClass)
        return scan(applicationClass.getClassLoader(), resourcePatternResolver, packageNames, annotationFilter)
    }

    /**
     * Scans for classes in the given package names
     *
     * @param resourcePatternResolver The resolver to use
     * @param packageNames The package names
     * @return The found classes
     */
    Set<Class> scan(ResourcePatternResolver resourcePatternResolver, Collection<String> packageNames, Closure<Boolean> annotationFilter = { String annotation -> annotation.startsWith('grails.') }) {
        ClassLoader classLoader = resourcePatternResolver.getClassLoader()
        return scan(classLoader, resourcePatternResolver, packageNames, annotationFilter)
    }

    /**
     * Scans for classes in the given package names
     *
     * @param classLoader The classloader to use to load classes
     * @param resourcePatternResolver The resolver
     * @param packageNames The package names
     * @param annotationFilter The filter
     * @return The classes
     */
    Set<Class> scan(ClassLoader classLoader, ResourcePatternResolver resourcePatternResolver, Collection<String> packageNames, Closure<Boolean> annotationFilter = { String annotation -> annotation.startsWith('grails.') }) {
        Set<Class> classes = []
        def visitor = new ClassAnnotationVisitor(classLoader, annotationFilter)
        for (String pkg in packageNames.unique(false)) {
            if (pkg == null) continue
            if (ignoredRootPackages().contains(pkg)) {
                continue
            }

            if (pkg == '') {
                // try the default package in case of a script without recursing into subpackages
                log.warn('The application defines a Groovy source using the default package. Please move all Groovy sources into a package.')
                String pattern = ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX + '*.class'
                scanUsingPattern(resourcePatternResolver, pattern, classLoader, visitor, classes)
            }
            else {
                String pattern = ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX +
                        ClassUtils.convertClassNameToResourcePath(pkg) + Settings.CLASS_RESOURCE_PATTERN

                scanUsingPattern(resourcePatternResolver, pattern, classLoader, visitor, classes)
            }
        }
        return classes
    }

    /**
     * Whether the given resource is excluded
     *
     * @param res The resource
     * @return True if it should be excluded
     */
    protected boolean isExcluded(Resource res) {
        String filename = res.filename
        return filename.contains('$') || filename.startsWith('gsp_') || filename.endsWith('_gson.class')
    }

    /**
     * @return The root packages to ignore by default
     */
    protected List ignoredRootPackages() {
        DEFAULT_IGNORED_ROOT_PACKAGES
    }

    private void scanUsingPattern(ResourcePatternResolver resourcePatternResolver, String pattern, ClassLoader classLoader, ClassAnnotationVisitor visitor, Set<Class> classes) {
        def resources = resourcePatternResolver.getResources(pattern)

        for (Resource res in resources) {
            // ignore closures / inner classes
            if (!isExcluded(res)) {
                try (InputStream input = res.inputStream) {
                    new ClassReader(input).accept(visitor, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
                }
                if (visitor.matched) {
                    classes << classLoader.loadClass(ClassUtils.convertResourcePathToClassName(visitor.className))
                }
            }
        }
    }

    private static class ClassAnnotationVisitor extends ClassVisitor {

        private final ClassLoader classLoader
        // Not Closure<Boolean>, for which a filter that relies on Groovy truth would fail with a ClassCastException
        private final Closure<?> annotationFilter
        private final Map<String, Boolean> selectableAnnotations = new HashMap<>()
        private final AnnotationValueVisitor valueVisitor
        String className
        boolean matched

        ClassAnnotationVisitor(ClassLoader classLoader, Closure<Boolean> annotationFilter) {
            super(Opcodes.ASM9)
            this.classLoader = classLoader
            this.annotationFilter = annotationFilter
            this.valueVisitor = new AnnotationValueVisitor(classLoader)
        }

        @Override
        void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            className = name
            matched = false
        }

        @Override
        AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            String name = Type.getType(descriptor).className
            // The filter is application code: only give it names it can load
            if (!visible || !isSelectable(name)) {
                return null
            }
            matched = matched || annotationFilter.call(name)
            // Leave all member visitors to ASM to skip.
            return valueVisitor
        }

        /**
         * Applies the rules by which Spring's annotation metadata lists the annotations of a class: plain
         * {@code java.lang} and {@code org.springframework.lang} annotations are left out, and so are
         * annotations that cannot be loaded, since they may come from compile-only dependencies.
         */
        private boolean isSelectable(String name) {
            Boolean selectable = selectableAnnotations.get(name)
            if (selectable == null) {
                selectable = !AnnotationFilter.PLAIN.matches(name) && isLoadable(name)
                selectableAnnotations.put(name, selectable)
            }
            return selectable
        }

        private boolean isLoadable(String name) {
            try {
                ClassUtils.forName(name, classLoader)
                return true
            } catch (ClassNotFoundException | LinkageError ignored) {
                return false
            }
        }
    }

    @CompileStatic
    @InheritConstructors
    @Slf4j
    private static class GrailsClasspathIgnoringResourceResolver extends PathMatchingResourcePatternResolver {

        GrailsClasspathIgnoringResourceResolver(Class applicationClass) {
            super(new DefaultResourceLoader(new ApplicationRelativeClassLoader(applicationClass)))
        }

        @Memoized(maxCacheSize = 20)
        protected Set<Resource> doFindAllClassPathResources(String path) throws IOException {
            Set<Resource> result = new LinkedHashSet<Resource>(16)
            ClassLoader cl = getClassLoader()
            Enumeration<URL> resourceUrls = (cl != null ? cl.getResources(path) : ClassLoader.getSystemResources(path))
            while (resourceUrls.hasMoreElements()) {

                URL url = resourceUrls.nextElement()
                // if the path is from a JAR file ignore, plugins inside JAR files will have their own mechanism for loading
                if (!url.path.contains('jar!/grails/')) {
                    result.add(convertClassLoaderURL(url))
                }

            }
            return result
        }

        @Memoized
        protected Resource[] findAllClassPathResources(String location) throws IOException {
            return super.findAllClassPathResources(location)
        }

        @Memoized
        protected Resource[] findPathMatchingResources(String locationPattern) throws IOException {
            return super.findPathMatchingResources(locationPattern)
        }

    }

    private static class ApplicationRelativeClassLoader extends URLClassLoader {

        final URL rootResource
        final Class applicationClass
        final boolean jarDeployed

        ApplicationRelativeClassLoader(Class applicationClass) {
            super([IOUtils.findRootResource(applicationClass)] as URL[])

            this.rootResource = getURLs()[0]
            this.applicationClass = applicationClass
            String urlStr = rootResource.toString()
            jarDeployed = urlStr.startsWith('jar:')
            try {
                URL withoutBang = new URL("${urlStr.substring(0, urlStr.length() - 2)}/")
                addURL(withoutBang)

            } catch (MalformedURLException ignored) {
                // ignore, running as a WAR
            }
        }

        @Override
        Enumeration<URL> getResources(String name) throws IOException {
            if (jarDeployed && name == '') {
                return applicationClass.getClassLoader().getResources(name)
            }
            else {
                return super.findResources(name)
            }
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            try {
                return super.loadClass(name, resolve)
            } catch (ClassNotFoundException cnfe) {
                return applicationClass.getClassLoader().loadClass(name)
            }
        }
    }

    /**
     * Rejects the annotation values that Spring's annotation metadata cannot represent either: an enum constant and a
     * nested annotation need their type, whereas a class value is only known by its name and may be absent.
     */
    private static class AnnotationValueVisitor extends AnnotationVisitor {

        private final ClassLoader classLoader
        private final Map<String, Class> types = new HashMap<>()

        AnnotationValueVisitor(ClassLoader classLoader) {
            super(Opcodes.ASM9)
            this.classLoader = classLoader
        }

        @Override
        void visitEnum(String name, String descriptor, String value) {
            Enum.valueOf((Class) resolve(Type.getType(descriptor).className), value)
        }

        @Override
        AnnotationVisitor visitAnnotation(String name, String descriptor) {
            String annotationName = Type.getType(descriptor).className
            if (AnnotationFilter.PLAIN.matches(annotationName)) {
                return null
            }
            resolve(annotationName)
            return this
        }

        @Override
        AnnotationVisitor visitArray(String name) {
            return this
        }

        private Class resolve(String typeName) {
            Class type = types.get(typeName)
            if (type == null) {
                try {
                    type = ClassUtils.forName(typeName, classLoader)
                } catch (ClassNotFoundException | LinkageError e) {
                    throw new TypeNotPresentException(typeName, e)
                }
                types.put(typeName, type)
            }
            return type
        }
    }
}
