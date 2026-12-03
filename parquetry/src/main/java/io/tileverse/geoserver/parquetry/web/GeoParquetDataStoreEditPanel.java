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
package io.tileverse.geoserver.parquetry.web;

import java.io.Serializable;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.wicket.markup.html.form.Form;
import org.apache.wicket.markup.html.panel.Panel;
import org.apache.wicket.model.IModel;
import org.geoserver.catalog.DataStoreInfo;
import org.geoserver.web.data.store.ParamInfo;

import io.tileverse.geoserver.web.storage.StorageAwareDataStoreEditPanel;
import io.tileverse.geoserver.web.storage.StorageParamsPanel.BackendSelection;
import io.tileverse.geoserver.web.storage.browser.PickMode;
import io.tileverse.geoserver.web.storage.browser.StorageBrowsing;

import io.tileverse.parquetry.geotools.parquet.GeoParquetDataStoreFactory;

/**
 * A store edit panel for the GeoParquet DataStore. The shared storage section renders the provider selector, the
 * selected backend's connection fields, and the memory cache toggle for a remote backend, ticked by the store's
 * default. The URL field browses for a GeoParquet file or a folder of them, with the Parquet columns. The layer
 * grouping is a row of buttons, with the partition levels below them (see {@link LayerGroupingPanel}).
 *
 * <p>Adapted from GeoServer's {@code PMTilesDataStoreEditPanel} (c) Open Source Geospatial Foundation, GPL-2.0.
 */
// S110: the GeoServer/Wicket panel hierarchy (DefaultDataStoreEditPanel) exceeds Sonar's parent-count limit.
@SuppressWarnings({"serial", "java:S110"})
public class GeoParquetDataStoreEditPanel extends StorageAwareDataStoreEditPanel {

    private static final String LOCATION_KEY = GeoParquetDataStoreFactory.GEOPARQUET_URI.key;

    public GeoParquetDataStoreEditPanel(String componentId, Form<DataStoreInfo> storeEditForm) {
        super(componentId, storeEditForm, BackendSelection.SINGLE_PROVIDER, true, List.of(LOCATION_KEY));
    }

    @Override
    protected Optional<StorageBrowsing> browsing(String locationKey) {
        if (!LOCATION_KEY.equals(locationKey)) {
            return Optional.empty();
        }
        StorageBrowsing browsing = StorageBrowsing.of(PickMode.FILE_OR_FOLDER, new ParquetFileColumns());
        return Optional.of(browsing);
    }

    /** The partition levels belong to the layer grouping row, and their own row is hidden. */
    @Override
    protected Panel getInputComponent(
            String componentId, IModel<Map<String, Serializable>> paramsModel, ParamInfo paramMetadata) {
        String key = paramMetadata.getName();
        if (LayerGroupingPanel.GROUPING_KEY.equals(key)) {
            return new LayerGroupingPanel(componentId, paramsModel);
        }
        if (LayerGroupingPanel.DEPTH_KEY.equals(key)) {
            return placeholder(componentId);
        }
        return super.getInputComponent(componentId, paramsModel, paramMetadata);
    }
}
