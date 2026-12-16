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

import java.io.File;
import java.io.IOException;
import java.util.Objects;

import javax.jcr.RepositoryException;
import javax.jcr.Session;

import org.apache.jackrabbit.vault.fs.Mounter;
import org.apache.jackrabbit.vault.fs.api.RepositoryAddress;
import org.apache.jackrabbit.vault.fs.api.VaultFileSystem;
import org.apache.jackrabbit.vault.fs.api.VaultFsConfig;
import org.apache.jackrabbit.vault.fs.api.WorkspaceFilter;
import org.apache.jackrabbit.vault.fs.config.AbstractVaultFsConfig;
import org.apache.jackrabbit.vault.fs.config.ConfigurationException;
import org.apache.jackrabbit.vault.util.Constants;
import org.osgi.service.component.annotations.Component;

@Component(service = VaultFsLocator.class)
public class VaultFsLocatorImpl implements VaultFsLocator {

    @Override
    public VaultFileSystem getFileSystem(RepositoryAddress repositoryAddress, File contentSyncRoot, Session session,
            WorkspaceFilter filter)
            throws RepositoryException, IOException, ConfigurationException {

        Objects.requireNonNull(filter, "filter");
        File metaInf = new File(contentSyncRoot.getParentFile(), Constants.META_INF);
        File vaultDirectory = new File(metaInf, Constants.VAULT_DIR);
        File configFile = new File(vaultDirectory, Constants.CONFIG_XML);
        VaultFsConfig config = configFile.exists() ? AbstractVaultFsConfig.load(configFile) : null;
        return Mounter.mount(config, filter, repositoryAddress, "/", session);
    }

}
