/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.sling.ide.impl.vlt;

import javax.jcr.Value;
import javax.jcr.nodetype.NodeType;
import javax.jcr.nodetype.PropertyDefinition;

public class VltPropertyDefinition implements PropertyDefinition {

    private NodeType declaringNodeType = null;
    private String name;
    private int onParentVersion;
    private boolean autoCreated;
    private boolean isMandatory;
    private boolean isProtected;
    private String[] availableQueryOperators;
    private Value[] defaultValues;
    private int requiredType;
    private String[] valueConstraints;
    private boolean fullTextSearchable;
    private boolean multiple;
    private boolean queryOrderable;

    @Override
    public NodeType getDeclaringNodeType() {
        return declaringNodeType;
    }
    
    void setDeclaringNodeType(NodeType nt) {
        this.declaringNodeType = nt;
    }

    @Override
    public String getName() {
        return name;
    }
    
    void setName(String name) {
        this.name = name;
    }

    @Override
    public int getOnParentVersion() {
        return onParentVersion;
    }
    
    void setOnParentVersion(int onParentVersion) {
        this.onParentVersion = onParentVersion;
    }

    @Override
    public boolean isAutoCreated() {
        return autoCreated;
    }
    
    void setAutoCreated(boolean autoCreated) {
        this.autoCreated = autoCreated;
    }

    @Override
    public boolean isMandatory() {
        return isMandatory;
    }
    
    void setMandatory(boolean mandatory) {
        this.isMandatory = mandatory;
    }

    @Override
    public boolean isProtected() {
        return isProtected;
    }
    
    void setProtected(boolean isProtected) {
        this.isProtected = isProtected;
    }

    @Override
    public String[] getAvailableQueryOperators() {
        return availableQueryOperators;
    }
    
    void setAvailableQueryOperators(String[] availableQueryOperators) {
        this.availableQueryOperators = availableQueryOperators;
    }

    @Override
    public Value[] getDefaultValues() {
        return defaultValues;
    }
    
    void setDefaultValues(Value[] values) {
        this.defaultValues = values;
    }

    @Override
    public int getRequiredType() {
        return requiredType;
    }
    
    void setRequiredType(int requiredType) {
        this.requiredType = requiredType;
    }

    @Override
    public String[] getValueConstraints() {
        return valueConstraints;
    }
    
    void setValueConstraints(String[] valueConstraints) {
        this.valueConstraints = valueConstraints;
    }

    @Override
    public boolean isFullTextSearchable() {
        return fullTextSearchable;
    }
    
    void setFullTextSearchable(boolean fullTextSearchable) {
        this.fullTextSearchable = fullTextSearchable;
    }

    @Override
    public boolean isMultiple() {
        return multiple;
    }
    
    void setMultiple(boolean multiple) {
        this.multiple = multiple;
    }

    @Override
    public boolean isQueryOrderable() {
        return queryOrderable;
    }
    
    void setQueryOrderable(boolean queryOrderable) {
        this.queryOrderable = queryOrderable;
    }

}
