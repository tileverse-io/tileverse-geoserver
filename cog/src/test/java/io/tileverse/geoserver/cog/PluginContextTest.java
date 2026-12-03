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
package io.tileverse.geoserver.cog;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.geoserver.catalog.CoverageReaderInputObjectConverter;
import org.geoserver.config.GeoServerReinitializer;
import org.geoserver.config.impl.GeoServerLifecycleHandler;
import org.geoserver.platform.ModuleStatus;
import org.geoserver.platform.ModuleStatusImpl;
import org.geoserver.security.password.EncryptedFieldsProvider;
import org.geoserver.web.data.resource.DataStorePanelInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ClassPathXmlApplicationContext;

import io.tileverse.geotools.cog.CogFormat;

import io.tileverse.geoserver.cog.web.CogCoverageStoreEditPanel;

import io.tileverse.cache.Cache;
import io.tileverse.cache.CacheManager;
import io.tileverse.cache.CachePool;
import io.tileverse.cache.PartitionSpec;

/** Loads the plugin's {@code applicationContext.xml} from the classpath root, where GeoServer looks for it. */
class PluginContextTest {

    /** A cache of the shared manager for the reset check, each entry weighing one byte. */
    private static final PartitionSpec<String, String> ONE_BYTE_ENTRIES =
            new PartitionSpec<>((key, value) -> 1, Duration.ofMinutes(1));

    private ClassPathXmlApplicationContext context;

    @BeforeEach
    void loadContext() {
        context = new ClassPathXmlApplicationContext("applicationContext.xml");
    }

    @AfterEach
    void closeContext() {
        if (context != null) {
            context.close();
        }
    }

    // A reload of GeoServer resets first. The directories and tile indexes of the COGs live in the shared caches.
    @Test
    void resetClearsTheCaches() {
        Cache<String, String> cache =
                CacheManager.getDefault().partition(CachePool.METADATA, "cog-plugin-context-test", ONE_BYTE_ENTRIES);
        cache.get("key", key -> "value");
        GeoServerLifecycleHandler handler = context.getBean("tileverseCogCachesReset", GeoServerLifecycleHandler.class);

        handler.onReset();

        assertThat(cache.getIfPresent("key")).isNull();
    }

    @Test
    void dataStorePanelBindsTheCogFormat() {
        DataStorePanelInfo panel = context.getBean("tileverseCogCoverageStorePanel", DataStorePanelInfo.class);

        assertThat(panel.getFactoryClass()).isEqualTo(CogFormat.class);
        assertThat(panel.getComponentClass()).isEqualTo(CogCoverageStoreEditPanel.class);
        assertThat(panel.getIcon()).isEqualTo("img/icons/cog-globe-tile-halo.svg");
    }

    @Test
    void moduleStatusReportsTheCommunityPlugin() {
        ModuleStatusImpl status = context.getBean("tileverseCogModuleStatus", ModuleStatusImpl.class);

        assertThat(status.getModule()).isEqualTo("tileverse-geoserver-cog");
        assertThat(status.getName()).isEqualTo("COG Coverage Store");
        assertThat(status.isAvailable()).isTrue();
        assertThat(status.isEnabled()).isTrue();
        assertThat(status.getCategory()).isEqualTo(ModuleStatus.Category.COMMUNITY);
    }

    @Test
    void registersTheCoverageReaderInputObjectConverter() {
        CogCoverageReaderInputObjectConverter converter = context.getBean(
                "tileverseCogCoverageReaderInputObjectConverter", CogCoverageReaderInputObjectConverter.class);

        assertThat(converter).isInstanceOf(CoverageReaderInputObjectConverter.class);
    }

    @Test
    void registersTheEncryptedFieldsProvider() {
        CogEncryptedFieldsProvider provider =
                context.getBean("tileverseCogEncryptedFieldsProvider", CogEncryptedFieldsProvider.class);

        assertThat(provider).isInstanceOf(EncryptedFieldsProvider.class);
    }

    @Test
    void registersTheSecretsDecrypter() {
        CogStoreSecretsDecrypter decrypter =
                context.getBean("tileverseCogStoreSecretsDecrypter", CogStoreSecretsDecrypter.class);
        assertThat(decrypter).isInstanceOf(GeoServerReinitializer.class);
    }
}
