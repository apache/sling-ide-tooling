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
package org.apache.sling.ide.transport;

import java.util.Set;

import org.apache.sling.ide.transport.Repository.CommandExecutionFlag;

public interface Command<T> {
    
    /**
     * Defines the major kinds of commands
     *
     */
    enum Kind {
        DELETE, ADD_OR_UPDATE, REORDER_CHILDREN;
    }

	Result<T> execute();

	RepositoryPath getPath();

    Set<CommandExecutionFlag> getFlags();
    
    /**
     * @return the kind, possibly <code>null</code>
     */
    Kind getKind();

    /**
     * Identifies a logical content root whose submitted changes must be committed together.
     *
     * @return an ancestor of this command's path, the path itself, or {@code null} when no grouping is needed
     */
    default RepositoryPath getBatchRoot() {
        return null;
    }

    /**
     * Identifies additional nodes this command may write as part of its own payload.
     *
     * @return non-null set of exact repository paths, excluding {@link #getPath()}
     */
    default Set<RepositoryPath> getInlineWritePaths() {
        return Set.of();
    }
}
