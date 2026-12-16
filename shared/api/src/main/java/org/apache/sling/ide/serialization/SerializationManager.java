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

import java.io.File;
import java.io.IOException;

import org.apache.sling.ide.filter.Filter;
import org.apache.sling.ide.sync.content.WorkspaceFile;
import org.apache.sling.ide.sync.content.WorkspacePath;
import org.apache.sling.ide.sync.content.WorkspaceResource;
import org.apache.sling.ide.transport.Repository;
import org.apache.sling.ide.transport.RepositoryPath;
import org.apache.sling.ide.transport.ResourceProxy;

public interface SerializationManager {

    /**
     * Checks if the given file is a serialization file.
     * 
     * <p>May load the file to check its contents.</p>
     * 
     * @param file the workspace file
     * @return true if the file is a serialization file
     */
    boolean isSerializationFile(WorkspaceFile file);

    /**
     * Returns the serialization file for the given resource and serialization kind.
     * 
     * @param baseResource the resource to get the serialisation file for
     * @param serializationKind the kind of serialization
     * @return the serialization file for the given resource. Never null, may not exist.
     */
    WorkspaceFile getSerializationFile(WorkspaceResource baseResource, SerializationKind serializationKind);

    /**
     * Returns the (remote) repository path for the given local path.
     * 
     * @param localPath the local path
     * @return the repository path
     */
    RepositoryPath getRepositoryPath(WorkspacePath localPath);

    /**
     * Maps a repository name to a local name.
     * 
     * @param repositoryName the repository name, must not be a path
     * @return the local name
     * 
     * @throws IllegalArgumentException if the repositoryName is null or contains slashes
     */
    String getLocalName(String repositoryName);

    /**
     * Creates a builder using the selected workspace filter.
     *
     * @param repository the repository to read from
     * @param contentSyncRoot the local content sync root
     * @param filter the filter to apply, must not be null
     * @return the serialization data builder
     * @throws SerializationException if the builder cannot be created or the filter is unsupported
     */
    SerializationDataBuilder newBuilder(Repository repository, File contentSyncRoot, Filter filter)
            throws SerializationException;

    /**
     * Reads the serialization data from the given file and creates a resource proxy
     * 
     * @param serializationFile the file to read
     * @return the resource proxy
     * @throws IOException
     */
    ResourceProxy readSerializationData(WorkspaceFile serializationFile) throws IOException;

    /**
     * Reads the node paths and property presence used to determine inline coverage.
     * The returned tree is for inspection only; use {@link #readSerializationData(WorkspaceFile)} to publish.
     *
     * @param serializationFile the file to inspect
     * @return the serialization structure, or null if the file does not exist
     * @throws IOException if the structure cannot be read
     */
    default SerializationStructure readSerializationStructure(WorkspaceFile serializationFile) throws IOException {
        ResourceProxy resource = readSerializationData(serializationFile);
        return resource == null ? null : SerializationStructure.fromResource(resource);
    }
    
    void destroy();
}
