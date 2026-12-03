/*
 * (c) Copyright 2026 Multiversio LLC. All rights reserved.
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 2 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */
package io.tileverse.geoserver.cog.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.geoserver.platform.ModuleStatusImpl;
import org.geoserver.web.ToolLinkInfo;
import org.geoserver.web.data.resource.DataStorePanelInfo;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import io.tileverse.geotools.cog.CogFormat;

import io.tileverse.geoserver.cog.CogCoverageReaderInputObjectConverter;
import io.tileverse.geoserver.cog.CogEncryptedFieldsProvider;
import io.tileverse.geoserver.cog.migration.CommunityCogMigration;
import io.tileverse.geoserver.cog.migration.CommunityCogMosaics;
import io.tileverse.geoserver.cog.web.CogCoverageStoreEditPanel;

/**
 * Loads each configuration class on its own: GeoServer Cloud imports {@link CogConfiguration} in every service and
 * {@link CogWebConfiguration} only where the web UI runs, and the former must not register the panel.
 */
class CogConfigurationTest {

    @Test
    void serviceConfigurationRegistersTheServiceBeansOnly() {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(CogConfiguration.class)) {
            assertThat(context.getBean("tileverseCogCoverageReaderInputObjectConverter"))
                    .isInstanceOf(CogCoverageReaderInputObjectConverter.class);
            assertThat(context.getBean("tileverseCogEncryptedFieldsProvider"))
                    .isInstanceOf(CogEncryptedFieldsProvider.class);
            ModuleStatusImpl status = context.getBean("tileverseCogModuleStatus", ModuleStatusImpl.class);
            assertThat(status.getModule()).isEqualTo("tileverse-geoserver-cog");
            assertThat(context.getBeansOfType(DataStorePanelInfo.class)).isEmpty();
        }
    }

    @Test
    void webConfigurationRegistersThePanelOnly() {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(CogWebConfiguration.class)) {
            DataStorePanelInfo panel = context.getBean("tileverseCogCoverageStorePanel", DataStorePanelInfo.class);
            assertThat(panel.getFactoryClass()).isEqualTo(CogFormat.class);
            assertThat(panel.getComponentClass()).isEqualTo(CogCoverageStoreEditPanel.class);
            assertThat(panel.getIcon()).isEqualTo("img/icons/cog-globe-tile-halo.svg");
            assertThat(context.getBeansOfType(ModuleStatusImpl.class)).isEmpty();
        }
    }

    // GeoServer looks for the icon file in the package of the icon base class. A wrong path shows a broken image.
    @Test
    void storeIconFileExists() {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(CogWebConfiguration.class)) {
            DataStorePanelInfo panel = context.getBean("tileverseCogCoverageStorePanel", DataStorePanelInfo.class);

            Class<?> iconBase = panel.getIconBase();
            assertThat(iconBase).isNotNull();
            assertThat(iconBase.getResource(panel.getIcon())).isNotNull();
        }
    }

    @Test
    void migrationConfigurationStandsAlone() {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(CogMigrationConfiguration.class)) {
            Object migration = context.getBean("tileverseCommunityCogMigration");
            Object mosaics = context.getBean("tileverseCommunityCogMosaics");

            assertThat(migration).isInstanceOf(CommunityCogMigration.class);
            assertThat(mosaics).isInstanceOf(CommunityCogMosaics.class);
            assertThat(context.getBeansOfType(ToolLinkInfo.class)).containsOnlyKeys("storeMigrationToolLink");
        }
    }
}
