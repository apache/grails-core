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
package org.grails.web.taglib;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Map;

import groovy.lang.ExpandoMetaClass;
import groovy.lang.GroovyObject;
import groovy.lang.MetaClass;
import groovy.lang.MetaClassImpl;
import groovy.lang.MetaMethod;
import org.codehaus.groovy.runtime.GroovyCategorySupport;

/**
 * Tells whether the properties of a tag library may be read through their {@code MetaProperty}, or
 * have to be read through {@link GroovyObject#getProperty(String)}.
 */
public final class TagLibraryPropertyAccess {

    private static final Class<?>[] GET_PROPERTY_PARAMETERS = {String.class};

    private static final ClassValue<Boolean> DECLARES_GET_PROPERTY = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("getProperty", GET_PROPERTY_PARAMETERS).getDeclaringClass() != GroovyObject.class;
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException(type.getName() + " is not a GroovyObject", e);
            }
        }
    };

    /**
     * The {@code getProperty} an {@link ExpandoMetaClass} calls in place of its own property access,
     * or {@code null} if this JVM denies access to it.
     */
    private static final VarHandle GET_PROPERTY_METHOD = findGetPropertyMethod();

    private TagLibraryPropertyAccess() {
    }

    private static VarHandle findGetPropertyMethod() {
        try {
            return MethodHandles.privateLookupIn(MetaClassImpl.class, MethodHandles.lookup())
                    .findVarHandle(MetaClassImpl.class, "getPropertyMethod", MetaMethod.class);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /**
     * @param tagLibrary The tag library
     * @param metaClass The metaclass of the tag library
     * @return Whether the class or the metaclass of the tag library, or an active category, may
     * replace property access
     */
    public static boolean isCustomized(GroovyObject tagLibrary, MetaClass metaClass) {
        if (GroovyCategorySupport.hasCategoryInCurrentThread()) {
            // a category may supply the getter
            return true;
        }
        if (tagLibrary instanceof Map<?, ?>) {
            // an entry takes precedence over a getter that is not public
            return true;
        }
        if (DECLARES_GET_PROPERTY.get(tagLibrary.getClass())) {
            return true;
        }
        Class<?> metaClassType = metaClass.getClass();
        if (metaClassType == MetaClassImpl.class) {
            // never calls a getProperty added to a metaclass, not even one it inherits
            return false;
        }
        if (metaClassType != ExpandoMetaClass.class) {
            // any other metaclass may implement property access itself
            return true;
        }
        if (GET_PROPERTY_METHOD == null) {
            return true;
        }
        // Set for a getProperty added to this metaclass, mixed in, or inherited from the metaclass of
        // a parent, an interface or Object. Method selection does not find all of these: it prefers
        // GroovyObject.getProperty(String) to one that takes a less specific parameter.
        MetaMethod getProperty = (MetaMethod) GET_PROPERTY_METHOD.get((MetaClassImpl) metaClass);
        return getProperty != null;
    }
}
