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
package grails.plugin.scaffolding;

import java.util.Locale;

import org.springframework.web.servlet.View;

/**
 * Java subclass exercising direct bytecode access ({@code getfield}/{@code putfield} with
 * descriptor {@code Z}) to the protected {@code enableNamespaceViewDefaults} field.
 */
public class JavaFieldAccessScaffoldingViewResolver extends ScaffoldingViewResolver {

    private final boolean initialFieldValue;
    private boolean lastObservedDuringLoadView;

    public JavaFieldAccessScaffoldingViewResolver() {
        this.initialFieldValue = this.enableNamespaceViewDefaults;
    }

    public JavaFieldAccessScaffoldingViewResolver(boolean enableNamespaceViewDefaults) {
        this.initialFieldValue = this.enableNamespaceViewDefaults;
        this.enableNamespaceViewDefaults = enableNamespaceViewDefaults;
    }

    public boolean readProtectedField() {
        return this.enableNamespaceViewDefaults;
    }

    public boolean getInitialFieldValue() {
        return this.initialFieldValue;
    }

    public boolean getLastObservedDuringLoadView() {
        return this.lastObservedDuringLoadView;
    }

    @Override
    protected View loadView(String viewName, Locale locale) throws Exception {
        this.lastObservedDuringLoadView = this.enableNamespaceViewDefaults;
        return super.loadView(viewName, locale);
    }
}
