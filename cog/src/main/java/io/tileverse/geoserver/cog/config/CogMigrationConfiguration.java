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

import org.geoserver.platform.GeoServerResourceLoader;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import io.tileverse.geoserver.cog.migration.CommunityCogMigration;
import io.tileverse.geoserver.cog.migration.CommunityCogMosaics;
import io.tileverse.geoserver.cog.migration.ImageioEnvironment;
import io.tileverse.geoserver.cog.migration.StorePasswords;
import io.tileverse.geoserver.web.storage.migration.StoreMigration;
import io.tileverse.geoserver.web.storage.migration.StoreMigrationWebConfiguration;

/**
 * Offers the migration of the stores of the community COG module to the COG store, on the store migration page of the
 * Tools menu.
 *
 * <p>GeoServer Cloud imports this class directly; vanilla GeoServer reaches the same beans through the plugin's
 * {@code applicationContext.xml}.
 */
@Configuration(proxyBeanMethods = false)
@Import(StoreMigrationWebConfiguration.class)
public class CogMigrationConfiguration {

    /**
     * The classes of the community module load through the class loader of the plugin: GeoServer loads both modules
     * from its web application.
     */
    @Bean
    StoreMigration tileverseCommunityCogMigration() {
        ClassLoader pluginClasses = CogMigrationConfiguration.class.getClassLoader();
        ImageioEnvironment environment = ImageioEnvironment.ofThisJvm();
        StorePasswords passwords = StorePasswords.ofGeoServer();
        return new CommunityCogMigration(environment, passwords, pluginClasses);
    }

    /**
     * Lists the mosaics of COG granules on the store migration page as not migratable yet. GeoServer always has a
     * resource loader; a context without one, such as a test of this class, gets a loader without data directory.
     */
    @Bean
    StoreMigration tileverseCommunityCogMosaics(ObjectProvider<GeoServerResourceLoader> resources) {
        GeoServerResourceLoader loader = resources.getIfAvailable(GeoServerResourceLoader::new);
        return new CommunityCogMosaics(loader);
    }
}
