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
package org.apache.sling.ide.sync.content;

import java.io.IOException;
import java.util.List;
import java.util.function.Function;

import org.apache.sling.ide.transport.CommandBatches.PlannedBatch;
import org.apache.sling.ide.transport.Repository;

/** Plans publication without retaining the commands' content across batches. */
public interface SyncBatchPlanner {
    /**
     * Discovers publication groups and defers loading each group's command payloads until preparation.
     *
     * @param repository destination used to prepare and run the commands
     * @param sources resource handles in preferred publication order
     * @param adapt resolves one handle for discovery or preparation without retaining its workspace wrapper
     * @param <S> resource handle type
     * @return independently committable publication groups
     * @throws IOException if discovery fails
     */
    <S> List<PlannedBatch> plan(Repository repository, List<S> sources,
            Function<? super S, ? extends WorkspaceResource> adapt) throws IOException;
}
