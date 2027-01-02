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
package grails.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/**
 * Mutable holder of artefact info.
 *
 * <p>A map this hands out never changes: the classes added after it was handed out go into a copy. A map that has not
 * been handed out since the last class was added is added to as it is, so that adding the classes of an application
 * one after the other does not copy the maps of the classes added before each one, nor look through the classes added
 * before for the one it replaces.</p>
 *
 * @author Marc Palmer (marc@anyware.co.uk)
 * @author Graeme Rocher
 */
public class DefaultArtefactInfo implements ArtefactInfo {

    private final LinkedHashSet<GrailsClass> grailsClasses = new LinkedHashSet<>();
    private Class<?>[] classes;
    private LinkedHashMap<String, GrailsClass> grailsClassesByName = new LinkedHashMap<>();
    private LinkedHashMap<String, Class<?>> classesByName = new LinkedHashMap<>();
    /** The unmodifiable view of {@link #grailsClassesByName} handed out since the last add, if any. */
    private volatile Map<String, GrailsClass> grailsClassesByNameView;
    /** The unmodifiable view of {@link #classesByName} handed out since the last add, if any. */
    private volatile Map<String, Class<?>> classesByNameView;
    private Map<String, GrailsClass> logicalPropertyNameToClassMap = new HashMap<>();
    @SuppressWarnings("rawtypes")
    public Map handlerData = new HashMap();
    private GrailsClass[] grailsClassesArray;

    /**
     * <p>Call to add a new class to this info object.</p>
     * <p>You <b>must</b> call refresh() later to update the arrays</p>
     * @param artefactClass
     */
    public synchronized void addGrailsClass(GrailsClass artefactClass) {
        addGrailsClassInternal(artefactClass, false);
    }

    private void addGrailsClassInternal(GrailsClass artefactClass, boolean atStart) {
        if (grailsClassesByNameView != null) {
            grailsClassesByName = new LinkedHashMap<>(grailsClassesByName);
            grailsClassesByNameView = null;
        }
        if (classesByNameView != null) {
            classesByName = new LinkedHashMap<>(classesByName);
            classesByNameView = null;
        }

        Class<?> actualClass = artefactClass.getClazz();
        boolean addToGrailsClasses = true;
        if (artefactClass instanceof InjectableGrailsClass) {
            addToGrailsClasses = ((InjectableGrailsClass) artefactClass).getAvailable();
        }
        if (addToGrailsClasses) {
            GrailsClass oldVersion = grailsClassesByName.put(actualClass.getName(), artefactClass);
            if (oldVersion != null) {
                grailsClasses.remove(oldVersion);
            }
        }
        classesByName.put(actualClass.getName(), actualClass);
        logicalPropertyNameToClassMap.put(artefactClass.getLogicalPropertyName(), artefactClass);

        if (!grailsClasses.contains(artefactClass)) {
            if (atStart) {
                grailsClasses.addFirst(artefactClass);
            }
            else {
                grailsClasses.addLast(artefactClass);
            }
        }
    }

    /**
     * Refresh the arrays generated from the maps.
     */
    public synchronized void updateComplete() {
        grailsClassesArray = grailsClasses.toArray(new GrailsClass[grailsClasses.size()]);
        // Make classes array
        classes = classesByName.values().toArray(new Class[classesByName.size()]);
    }

    public Class<?>[] getClasses() {
        return classes;
    }

    public GrailsClass[] getGrailsClasses() {
        return grailsClassesArray;
    }

    public Map<String, Class<?>> getClassesByName() {
        Map<String, Class<?>> view = classesByNameView;
        if (view == null) {
            synchronized (this) {
                view = classesByNameView;
                if (view == null) {
                    view = Collections.unmodifiableMap(classesByName);
                    classesByNameView = view;
                }
            }
        }
        return view;
    }

    public Map<String, GrailsClass> getGrailsClassesByName() {
        Map<String, GrailsClass> view = grailsClassesByNameView;
        if (view == null) {
            synchronized (this) {
                view = grailsClassesByNameView;
                if (view == null) {
                    view = Collections.unmodifiableMap(grailsClassesByName);
                    grailsClassesByNameView = view;
                }
            }
        }
        return view;
    }

    public GrailsClass getGrailsClass(String name) {
        return getGrailsClassesByName().get(name);
    }

    public GrailsClass getGrailsClassByLogicalPropertyName(String logicalName) {
        return logicalPropertyNameToClassMap.get(logicalName);
    }

    public synchronized void addOverridableGrailsClass(GrailsClass artefactGrailsClass) {
        addGrailsClassInternal(artefactGrailsClass, true);
    }
}
