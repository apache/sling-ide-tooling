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
package org.apache.sling.ide.serialization;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.apache.sling.ide.transport.Repository;
import org.apache.sling.ide.transport.RepositoryPath;
import org.apache.sling.ide.transport.ResourceProxy;

/** Describes inline nodes for discovery without carrying publishable property values. */
public final class SerializationStructure {
    private final RepositoryPath path;
    private final String primaryType;
    private final List<SerializationStructure> coveredChildren;

    /**
     * Captures a node and the children defined inline, excluding references.
     *
     * @param path repository path of the node
     * @param primaryType explicit primary type, or null if unspecified
     * @param coveredChildren direct children with inline content
     */
    public SerializationStructure(RepositoryPath path, String primaryType, List<SerializationStructure> coveredChildren) {
        this.path = Objects.requireNonNull(path, "path");
        this.primaryType = primaryType;
        this.coveredChildren = List.copyOf(coveredChildren);
    }

    /**
     * Extracts structure from already parsed content.
     *
     * @param resource parsed content, must not be null
     * @return a structure with no publishable property values
     */
    public static SerializationStructure fromResource(ResourceProxy resource) {
        Objects.requireNonNull(resource, "resource");
        return new SerializationStructure(resource.getPath(),
                (String) resource.getProperties().get(Repository.JCR_PRIMARY_TYPE),
                resource.getCoveredChildren().stream().map(SerializationStructure::fromResource)
                        .collect(Collectors.toList()));
    }

    /** @return the node's repository path */
    public RepositoryPath getPath() {
        return path;
    }

    /** @return the explicit primary type, or null if unspecified */
    public String getPrimaryType() {
        return primaryType;
    }

    /** @return the direct children defined inline */
    public List<SerializationStructure> getCoveredChildren() {
        return coveredChildren;
    }

    /**
     * Looks up a descendant reachable through inline definitions only.
     *
     * @param target the repository path to find
     * @return the descendant, or null if not covered
     */
    public SerializationStructure getCoveredDescendant(RepositoryPath target) {
        Objects.requireNonNull(target, "target");
        for (SerializationStructure child : coveredChildren) {
            if (child.path.equals(target)) {
                return child;
            }
            if (child.path.isAncestor(target)) {
                return child.getCoveredDescendant(target);
            }
        }
        return null;
    }
}
