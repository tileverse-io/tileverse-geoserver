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

import org.geoserver.web.data.resource.DataStorePanelInfo;
import org.geoserver.web.data.store.StoreEditPanel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.tileverse.geotools.cog.CogFormat;

import io.tileverse.geoserver.cog.web.CogCoverageStoreEditPanel;

/**
 * Registers the COG store edit panel in the GeoServer web UI.
 *
 * <p>Separate from {@link CogConfiguration} because it references gs-web-core types, available only in the web UI:
 * GeoServer Cloud imports it in the web UI service alone, while vanilla GeoServer loads both classes through the
 * plugin's {@code applicationContext.xml}. Bean names use the {@code tileverseCog} prefix of {@link CogConfiguration}.
 */
@Configuration(proxyBeanMethods = false)
public class CogWebConfiguration {

    @Bean
    @SuppressWarnings("unchecked")
    DataStorePanelInfo tileverseCogCoverageStorePanel() {
        DataStorePanelInfo panelInfo = new DataStorePanelInfo();
        panelInfo.setId("cogRaster");
        panelInfo.setFactoryClass(CogFormat.class);
        Class<?> componentClass = CogCoverageStoreEditPanel.class;
        panelInfo.setComponentClass((Class<StoreEditPanel>) componentClass);
        // GeoServer looks for the icon file in the package of the icon base class.
        panelInfo.setIconBase(componentClass);
        panelInfo.setIcon("img/icons/cog-globe-tile-halo.svg");
        return panelInfo;
    }
}
