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
package grails.util;

import java.lang.annotation.Annotation;
import java.lang.annotation.AnnotationFormatError;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tells cheaply whether a method of a class can carry an annotation, before a search that looks at every method of
 * the class and, for each, at the methods it overrides in its superclasses and interfaces.
 *
 * <p>{@link #isCandidateClass(Class)} returns {@code false} only when no method declared by the class, by one of
 * its superclasses, or by one of the interfaces they implement, directly or through other interfaces, carries an
 * annotation that is the annotation itself, one the annotation is a meta-annotation of at any depth, or a container
 * of repeated annotations whose element is one of those. A search for the annotation on the methods of the class,
 * directly present or as a meta-annotation, such as Spring's {@code MethodIntrospector.selectMethods} with
 * {@code AnnotatedElementUtils.findMergedAnnotation}, finds nothing on such a class: each method it looks at is
 * declared somewhere in that hierarchy, each method it looks at the annotations of for an override is too, and each
 * annotation it finds is one of those annotations or one of their meta-annotations.</p>
 *
 * <p>The check reads the declared methods of each class and interface once, and the meta-annotations of each
 * annotation type once, so that classes sharing interfaces, such as classes implementing the same Groovy traits,
 * share the work. A class or annotation type the check cannot read, because a class it names is missing, is a
 * candidate: the check leaves it to the search.</p>
 *
 * <p>An instance is safe to use from several threads. It keeps what it has read for as long as it is referenced,
 * so a caller that checks the classes of the beans of an application context while it starts drops the instance
 * once it is done.</p>
 *
 * @since 10.0
 */
public final class MethodAnnotationCandidates {

    private final Class<? extends Annotation> annotationType;

    /**
     * Whether the annotation is in a {@code java} package, and can therefore be carried by the methods of classes of
     * the JDK, which otherwise carry none of the annotations of an application or a library.
     */
    private final boolean javaAnnotation;

    private final Map<Class<?>, Boolean> candidates = new ConcurrentHashMap<>();

    private final Map<Class<?>, Boolean> matchingAnnotationTypes = new ConcurrentHashMap<>();

    /**
     * @param annotationType the annotation the methods are searched for
     */
    public MethodAnnotationCandidates(Class<? extends Annotation> annotationType) {
        this.annotationType = Objects.requireNonNull(annotationType, "annotationType");
        this.javaAnnotation = annotationType.getName().startsWith("java.");
    }

    /**
     * @return the annotation the methods are searched for
     */
    public Class<? extends Annotation> getAnnotationType() {
        return annotationType;
    }

    /**
     * Whether a method of the given class can carry the annotation, directly or as a meta-annotation.
     *
     * @param type the class or interface to check
     * @return {@code false} if no method declared in the hierarchy of the class carries the annotation or an
     *         annotation meta-annotated with it, and {@code true} otherwise, or when the class cannot be read
     */
    public boolean isCandidateClass(Class<?> type) {
        Objects.requireNonNull(type, "type");
        Boolean candidate = candidates.get(type);
        if (candidate == null) {
            // not computeIfAbsent: the computation asks for the superclass and interfaces, which would update the
            // map from within its own update
            candidate = computeCandidate(type);
            candidates.put(type, candidate);
        }
        return candidate;
    }

    private boolean computeCandidate(Class<?> type) {
        if (type == Object.class || (!javaAnnotation && type.getName().startsWith("java."))) {
            return false;
        }
        try {
            if (declaresAnnotatedMethod(type)) {
                return true;
            }
            Class<?> superclass = type.getSuperclass();
            if (superclass != null && isCandidateClass(superclass)) {
                return true;
            }
            for (Class<?> implemented : type.getInterfaces()) {
                if (isCandidateClass(implemented)) {
                    return true;
                }
            }
            return false;
        }
        catch (LinkageError | RuntimeException | AnnotationFormatError ex) {
            return true;
        }
    }

    private boolean declaresAnnotatedMethod(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            for (Annotation annotation : method.getDeclaredAnnotations()) {
                if (isMatchingAnnotationType(annotation.annotationType())) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isMatchingAnnotationType(Class<? extends Annotation> type) {
        Boolean matching = matchingAnnotationTypes.get(type);
        if (matching == null) {
            matching = computeMatching(type);
            matchingAnnotationTypes.put(type, matching);
        }
        return matching;
    }

    /**
     * Whether the annotation is reached from the given annotation type through its meta-annotations, at any depth,
     * or through the element type of a container of repeated annotations.
     */
    private boolean computeMatching(Class<? extends Annotation> type) {
        try {
            Deque<Class<?>> queue = new ArrayDeque<>();
            Set<Class<?>> seen = new HashSet<>();
            queue.add(type);
            seen.add(type);
            while (!queue.isEmpty()) {
                Class<?> current = queue.poll();
                if (current == annotationType) {
                    return true;
                }
                for (Annotation metaAnnotation : current.getDeclaredAnnotations()) {
                    Class<? extends Annotation> metaAnnotationType = metaAnnotation.annotationType();
                    if (seen.add(metaAnnotationType)) {
                        queue.add(metaAnnotationType);
                    }
                }
                Class<?> repeated = repeatedAnnotationType(current);
                if (repeated != null && seen.add(repeated)) {
                    queue.add(repeated);
                }
            }
            return false;
        }
        catch (LinkageError | RuntimeException | AnnotationFormatError ex) {
            return true;
        }
    }

    /**
     * The element type of the given annotation type when it can contain repeated annotations: its {@code value}
     * attribute is an array of annotations.
     */
    private static Class<?> repeatedAnnotationType(Class<?> annotationType) {
        Method value;
        try {
            value = annotationType.getDeclaredMethod("value");
        }
        catch (NoSuchMethodException ex) {
            return null;
        }
        Class<?> returnType = value.getReturnType();
        if (returnType.isArray() && returnType.getComponentType().isAnnotation()) {
            return returnType.getComponentType();
        }
        return null;
    }
}
