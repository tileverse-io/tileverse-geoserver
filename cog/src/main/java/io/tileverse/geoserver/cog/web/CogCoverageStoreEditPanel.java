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
package io.tileverse.geoserver.cog.web;

import java.io.Serializable;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import org.apache.wicket.AttributeModifier;
import org.apache.wicket.markup.html.form.Form;
import org.apache.wicket.markup.html.form.FormComponent;
import org.apache.wicket.model.IModel;
import org.apache.wicket.model.PropertyModel;
import org.apache.wicket.model.ResourceModel;
import org.geoserver.catalog.CoverageStoreInfo;

import io.tileverse.geotools.cog.CogListingLimit;

import io.tileverse.geoserver.web.storage.NumberParamPanel;
import io.tileverse.geoserver.web.storage.StorageAwareCoverageStoreEditPanel;
import io.tileverse.geoserver.web.storage.browser.PickMode;
import io.tileverse.geoserver.web.storage.browser.StorageBrowsing;

/**
 * The edit panel of COG coverage stores. The storage section shows the byte-range cache ticked by default: a COG store
 * caches the ranges read from remote storage unless the store turns the cache off. Its URL placeholder shows the three
 * accepted forms: one object, a directory, a glob. It adds the listing limit of the store below the URL field. Its URL
 * field browses for a COG file or a folder of them, with the COG columns.
 *
 * <p>Its markup extends the one of {@link StorageAwareCoverageStoreEditPanel} with the listing limit field.
 */
@SuppressWarnings({"serial", "java:S110"}) // Wicket panels need no serialVersionUID; the deep hierarchy is GeoServer's
public class CogCoverageStoreEditPanel extends StorageAwareCoverageStoreEditPanel {

    /** A listing examines at least one entry. */
    private static final int LOWEST_LIMIT = 1;

    private static final String CACHING_KEY = "storage.caching.enabled";

    public CogCoverageStoreEditPanel(String componentId, Form<CoverageStoreInfo> storeEditForm) {
        super(componentId, storeEditForm);
        IModel<Map<String, Serializable>> connectionParameters =
                new PropertyModel<>(storeEditForm.getModel(), "connectionParameters");
        add(listingLimitPanel(connectionParameters));
    }

    /**
     * Optional: an empty field leaves the limit of the deployment in force and shows it as sample text. Its tooltip
     * warns about high limits.
     */
    private static NumberParamPanel<Integer> listingLimitPanel(IModel<Map<String, Serializable>> connectionParameters) {
        ListingLimitModel limit = new ListingLimitModel(connectionParameters);
        IModel<String> label = new ResourceModel("CogCoverageStoreEditPanel.listingLimit", "Listing limit");
        NumberParamPanel<Integer> panel = new NumberParamPanel<>("listingLimitPanel", limit, label, Integer.class);
        panel.setMinimum(LOWEST_LIMIT);
        IModel<String> warning = new ResourceModel("CogCoverageStoreEditPanel.listingLimit.tooltip", "");
        panel.add(AttributeModifier.replace("title", warning));
        IModel<String> sampleText = () -> limitOfAnEmptyField(limit);
        FormComponent<Integer> field = panel.getFormComponent();
        field.add(AttributeModifier.replace("placeholder", sampleText));
        return panel;
    }

    /** The environment placeholder kept by the store, else the limit of the deployment as read by this server. */
    private static String limitOfAnEmptyField(ListingLimitModel limit) {
        Optional<String> kept = limit.environmentPlaceholder();
        if (kept.isPresent()) {
            return kept.get();
        }
        int ofTheDeployment = CogListingLimit.of(OptionalInt.empty());
        return Integer.toString(ofTheDeployment);
    }

    /**
     * A COG file or a folder of them, with the COG columns. A local choice is written as an absolute path: GeoServer's
     * file sandbox reads a {@code file:} URL of a coverage store as a file name relative to the working directory of
     * the server, and checks an absolute path as written.
     */
    @Override
    protected Optional<StorageBrowsing> browsing() {
        StorageBrowsing browsing = StorageBrowsing.of(PickMode.FILE_OR_FOLDER, new CogFileColumns());
        return Optional.of(browsing.withLocalPaths());
    }

    /** The byte-range cache is on by default for a COG store; tileverse declares it off. */
    @Override
    protected Map<String, Serializable> storeDefaults() {
        return Map.of(CACHING_KEY, Boolean.TRUE);
    }

    /**
     * The key of the placeholder, not {@code CogCoverageStoreEditPanel.url}: GeoServer looks the label {@code url} up
     * under that key first. The placeholder would then name the field in the Browse dialog and in its messages.
     */
    @Override
    protected String urlPlaceholderKey() {
        return "CogCoverageStoreEditPanel.urlExamples";
    }
}
