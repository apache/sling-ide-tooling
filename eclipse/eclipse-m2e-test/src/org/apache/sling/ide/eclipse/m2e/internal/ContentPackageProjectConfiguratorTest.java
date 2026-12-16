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
package org.apache.sling.ide.eclipse.m2e.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.apache.sling.ide.eclipse.core.ProjectUtil;
import org.apache.sling.ide.test.impl.helpers.ProjectAdapter;
import org.apache.sling.ide.test.impl.helpers.TemporaryProject;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.m2e.core.MavenPlugin;
import org.eclipse.m2e.core.project.ResolverConfiguration;
import org.junit.Rule;
import org.junit.Test;

public class ContentPackageProjectConfiguratorTest {

    private static final IPath SOURCE_FILTER = Path.fromPortableString("src/main/content/META-INF/vault/filter.xml");
    private static final IPath GENERATED_FILTER = Path.fromPortableString("out/different/META-INF/vault/filter.xml");

    @Rule
    public TemporaryProject temporary = new TemporaryProject();

    @Test
    public void usesGeneratedFilterFromEffectiveWorkDirectory() throws Exception {
        configureProject("<filterSource>" + SOURCE_FILTER.toPortableString() + "</filterSource>");
        IProject project = temporary.getProject();
        IFile generatedFilter = project.getFile(GENERATED_FILTER);
        assertEquals(generatedFilter.getLocation(), ProjectUtil.findFilterPath(project));
        var generatedFile = generatedFilter.getLocation().toFile().toPath();
        String mergedFilter = Files.readString(generatedFile);
        assertTrue(mergedFilter.contains("/content/inline"));
        assertTrue(mergedFilter.contains("/content/source"));

        writeFile(SOURCE_FILTER, filter("/content/changed"));
        ResourcesPlugin.getWorkspace().build(IncrementalProjectBuilder.INCREMENTAL_BUILD, new NullProgressMonitor());
        assertTrue(Files.readString(generatedFile).contains("/content/changed"));
    }

    @Test
    public void keepsSourceLookupForConventionallyDiscoveredFilter() throws Exception {
        configureProject("");
        IProject project = temporary.getProject();
        assertTrue(project.getFile(GENERATED_FILTER).exists());
        assertEquals(project.getFile(SOURCE_FILTER).getLocation(), ProjectUtil.findFilterPath(project));
    }

    @Test
    public void restoresSourceLookupWhenMavenNatureIsRemoved() throws Exception {
        configureProject("<filterSource>" + SOURCE_FILTER.toPortableString() + "</filterSource>");
        IProject project = temporary.getProject();
        assertEquals(project.getFile(GENERATED_FILTER).getLocation(), ProjectUtil.findFilterPath(project));

        MavenPlugin.getProjectConfigurationManager().disableMavenNature(project, new NullProgressMonitor());

        assertEquals(project.getFile(SOURCE_FILTER).getLocation(), ProjectUtil.findFilterPath(project));
    }

    private void configureProject(String filterSource) throws Exception {
        IProject project = temporary.getProject();
        new ProjectAdapter(project).ensureDirectoryExists(Path.fromPortableString("src/main/content/jcr_root"));
        writeFile(SOURCE_FILTER, filter("/content/source"));
        writeFile(Path.fromPortableString("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>example</groupId><artifactId>generated-filter</artifactId><version>1.0</version>
                  <packaging>content-package</packaging>
                  <build>
                    <directory>${project.basedir}/out</directory>
                    <plugins><plugin>
                      <groupId>org.apache.jackrabbit</groupId><artifactId>filevault-package-maven-plugin</artifactId>
                      <version>1.3.6</version><extensions>true</extensions>
                      <configuration>
                        <workDirectory>${project.build.directory}/different</workDirectory>
                        %s
                        <filters><filter><root>/content/inline</root></filter></filters>
                      </configuration>
                    </plugin></plugins>
                  </build>
                </project>
                """.formatted(filterSource));

        var monitor = new NullProgressMonitor();
        MavenPlugin.getProjectConfigurationManager().enableMavenNature(project, new ResolverConfiguration(), monitor);
        ResourcesPlugin.getWorkspace().build(IncrementalProjectBuilder.FULL_BUILD, monitor);
    }

    private void writeFile(IPath path, String content) throws CoreException {
        new ProjectAdapter(temporary.getProject()).createOrUpdateFile(path,
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
    }

    private static String filter(String root) {
        return "<workspaceFilter version=\"1.0\"><filter root=\"" + root + "\"/></workspaceFilter>";
    }
}
