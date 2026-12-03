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
package io.tileverse.geoserver.web.storage;

import java.io.IOException;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import org.apache.wicket.AttributeModifier;
import org.apache.wicket.Component;
import org.apache.wicket.markup.html.form.Form;
import org.apache.wicket.markup.html.list.ListItem;
import org.apache.wicket.markup.html.list.ListView;
import org.apache.wicket.markup.html.panel.EmptyPanel;
import org.apache.wicket.markup.html.panel.Panel;
import org.apache.wicket.model.IModel;
import org.apache.wicket.model.ResourceModel;
import org.geoserver.catalog.DataStoreInfo;
import org.geoserver.catalog.NamespaceInfo;
import org.geoserver.catalog.ResourcePool;
import org.geoserver.catalog.StoreInfo;
import org.geoserver.catalog.WorkspaceInfo;
import org.geoserver.web.GeoServerApplication;
import org.geoserver.web.data.store.DefaultDataStoreEditPanel;
import org.geoserver.web.data.store.ParamInfo;
import org.geoserver.web.util.MapModel;
import org.geotools.api.data.DataAccessFactory;
import org.geotools.api.data.DataAccessFactory.Param;

import io.tileverse.geoserver.web.storage.StorageParamsPanel.BackendSelection;
import io.tileverse.geoserver.web.storage.browser.StorageBrowsing;
import io.tileverse.geoserver.web.storage.browser.StorageLocationField;

/**
 * Base store edit panel for the parquetry DataStores: GeoServer's stock panel renders the core parameters, and one
 * {@link StorageParamsPanel} takes the row of the first {@code storage.*} parameter, blanking the other storage rows.
 * The section thus appears where the factory lists its storage parameters, with no markup slot needed in subclasses.
 *
 * <p>A {@code storage.*} parameter declared by the store's factory with a default of its own seeds that default, over
 * the one declared by tileverse: a store may turn the byte-range cache on by default, for instance.
 *
 * <p>A subclass returning a {@link StorageBrowsing} from {@link #browsing(String)} for a location parameter gets a
 * "Browse..." button next to its field.
 *
 * <p>The namespace has no row: the page keeps it equal to the namespace of the workspace of the store, and GeoServer's
 * row could only show it.
 *
 * <p>The tooltip of a parameter row is the description of the parameter, in English, as on GeoServer's own page. A
 * bundle entry {@code <key>.tooltip} translates it.
 *
 * <p>Adapted from GeoServer's {@code PMTilesDataStoreEditPanel} (c) Open Source Geospatial Foundation, GPL-2.0.
 */
// S110: the GeoServer/Wicket panel hierarchy (DefaultDataStoreEditPanel) exceeds Sonar's parent-count limit.
@SuppressWarnings({"serial", "java:S110"})
public abstract class StorageAwareDataStoreEditPanel extends DefaultDataStoreEditPanel {

    private static final String NAMESPACE_KEY = "namespace";
    private static final String TITLE_ATTRIBUTE = "title";

    /** The ids of the parameter rows and of their input, in the markup of GeoServer's stock panel. */
    private static final String PARAMETER_ROWS_ID = "parameters";

    private static final String PARAMETER_INPUT_ID = "parameterPanel";

    private final BackendSelection selection;
    private final boolean cachingParameters;

    /** The connection parameters able to hold the store URL, one per store type edited by the panel. */
    private final List<String> locationKeys;

    /** The defaults declared by the store's factory for its {@code storage.*} parameters, by key. */
    private final Map<String, Serializable> storeDefaults;

    /** The descriptions of the other parameters, by key, shown as the tooltips of their rows. */
    private final Map<String, String> parameterDescriptions;

    /**
     * Created once, for the first {@code storage.*} parameter; relies on GeoServer's parameter list reusing its items,
     * since a repopulated list would give that parameter a placeholder and drop the section.
     */
    private StorageParamsPanel storageSection;

    /** Stand-ins for the other {@code storage.*} parameters, and for the parameters rendered by another row. */
    private final List<Component> storagePlaceholders = new ArrayList<>();

    /** A panel reading no store URL: a single-provider store opens on its stored provider only. */
    protected StorageAwareDataStoreEditPanel(
            String componentId,
            Form<DataStoreInfo> storeEditForm,
            BackendSelection selection,
            boolean cachingParameters) {
        this(componentId, storeEditForm, selection, cachingParameters, List.of());
    }

    /**
     * @param locationKeys the connection parameters able to hold the store URL, one per store type edited by the panel;
     *     a single-provider store naming no provider opens on the backend selected by that URL
     */
    protected StorageAwareDataStoreEditPanel(
            String componentId,
            Form<DataStoreInfo> storeEditForm,
            BackendSelection selection,
            boolean cachingParameters,
            List<String> locationKeys) {
        super(componentId, storeEditForm);
        this.selection = selection;
        this.cachingParameters = cachingParameters;
        this.locationKeys = List.copyOf(locationKeys);
        this.storeDefaults = storageDefaultsOf(storeEditForm.getModelObject());
        this.parameterDescriptions = descriptionsOf(storeEditForm.getModelObject());
    }

    /**
     * The defaults of the {@code storage.*} parameters declared by the factory of the store. A deprecated parameter has
     * none, as on GeoServer's own page.
     */
    private static Map<String, Serializable> storageDefaultsOf(DataStoreInfo store) {
        Map<String, Serializable> defaults = new HashMap<>();
        for (Param param : factoryOf(store).getParametersInfo()) {
            if (isStorageParam(param.key) && !param.isDeprecated() && param.sample instanceof Serializable sample) {
                defaults.put(param.key, sample);
            }
        }
        return defaults;
    }

    /** The descriptions of the parameters outside the storage section, as GeoServer's page shows them. */
    private static Map<String, String> descriptionsOf(DataStoreInfo store) {
        Map<String, String> descriptions = new HashMap<>();
        for (Param param : factoryOf(store).getParametersInfo()) {
            String description = new ParamInfo(param).getTitle();
            if (!isStorageParam(param.key) && description != null) {
                descriptions.put(param.key, description);
            }
        }
        return descriptions;
    }

    private static DataAccessFactory factoryOf(DataStoreInfo store) {
        ResourcePool resourcePool = GeoServerApplication.get().getCatalog().getResourcePool();
        try {
            return resourcePool.getDataStoreFactory(store);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The pick mode and the format columns of the Browse button of a location parameter. The default is an empty
     * result, and the parameter keeps GeoServer's text field.
     *
     * <p>The row stores the text as typed. GeoServer's stock row also prefixes a parameter named {@code url} with
     * {@code file://} and checks that the file exists; this row does neither.
     *
     * @param locationKey the key of a connection parameter of the store
     */
    protected Optional<StorageBrowsing> browsing(String locationKey) {
        return Optional.empty();
    }

    @Override
    protected void onBeforeRender() {
        super.onBeforeRender();
        DataStoreInfo storeInfo = (DataStoreInfo) storeEditForm.getModelObject();
        alignNamespaceWithWorkspace(storeInfo);
        hidePlaceholderRows();
        dropTooltipFromStorageSection();
        translateParameterTooltips();
    }

    /**
     * GeoServer syncs the namespace only when the workspace dropdown changes, which never happens on the
     * workspace-scoped "Add new store" page; the default workspace's namespace would then break WFS GetFeature, whose
     * catalog lookup is keyed by namespace.
     */
    private void alignNamespaceWithWorkspace(DataStoreInfo storeInfo) {
        WorkspaceInfo workspace = storeInfo.getWorkspace();
        if (workspace == null) {
            return;
        }
        NamespaceInfo namespace = GeoServerApplication.get().getCatalog().getNamespaceByPrefix(workspace.getName());
        if (namespace == null) {
            return;
        }
        storeInfo.getConnectionParameters().put(NAMESPACE_KEY, namespace.getURI());
    }

    /** Hides the whole row, not only the placeholder, because GeoServer's theme pads every row. */
    private void hidePlaceholderRows() {
        storagePlaceholders.forEach(placeholder -> placeholder.getParent().setVisible(false));
    }

    /** GeoServer's stock list adds the hosted parameter's description as a tooltip, wrong for a whole section. */
    private void dropTooltipFromStorageSection() {
        if (storageSection == null) {
            return;
        }
        removeTitles(storageSection);
    }

    /** Replaces the description added as a tooltip by GeoServer's stock list with its translation. */
    private void translateParameterTooltips() {
        ListView<?> rows = (ListView<?>) get(PARAMETER_ROWS_ID);
        for (Component row : rows) {
            translateTooltipOf((ListItem<?>) row);
        }
    }

    private void translateTooltipOf(ListItem<?> row) {
        String key = String.valueOf(row.getModelObject());
        String description = parameterDescriptions.get(key);
        Component input = row.get(PARAMETER_INPUT_ID);
        if (description == null || input == null || hasTranslatedTooltip(input)) {
            return;
        }
        removeTitles(input);
        input.add(new TranslatedTooltip(Tooltips.of(key, input, description)));
    }

    private static boolean hasTranslatedTooltip(Component input) {
        return !input.getBehaviors(TranslatedTooltip.class).isEmpty();
    }

    private static void removeTitles(Component component) {
        List<AttributeModifier> modifiers = component.getBehaviors(AttributeModifier.class);
        for (AttributeModifier modifier : modifiers) {
            if (TITLE_ATTRIBUTE.equals(modifier.getAttribute())) {
                component.remove(modifier);
            }
        }
    }

    @Override
    protected Panel getInputComponent(
            String componentId, IModel<Map<String, Serializable>> paramsModel, ParamInfo paramMetadata) {
        if (NAMESPACE_KEY.equals(paramMetadata.getName())) {
            return placeholder(componentId);
        }
        Optional<StorageBrowsing> browsing = browsing(paramMetadata.getName());
        if (browsing.isPresent()) {
            return locationField(componentId, paramsModel, paramMetadata, browsing.get());
        }
        if (!isStorageParam(paramMetadata.getName())) {
            return super.getInputComponent(componentId, paramsModel, paramMetadata);
        }
        if (storageSection == null) {
            IModel<String> location = () -> locationIn(paramsModel.getObject());
            storageSection = new StorageParamsPanel(
                    componentId, paramsModel, location, selection, cachingParameters, storeDefaults);
            return storageSection;
        }
        return placeholder(componentId);
    }

    /** GeoServer's text row of the parameter, with a Browse button: the same label and required mark. */
    private StorageLocationField locationField(
            String componentId,
            IModel<Map<String, Serializable>> paramsModel,
            ParamInfo paramMetadata,
            StorageBrowsing browsing) {
        String key = paramMetadata.getName();
        IModel<String> location = new MapModel<>(paramsModel, key);
        IModel<String> label = new ResourceModel(key, key);
        boolean required = paramMetadata.isRequired();
        return new StorageLocationField(componentId, location, label, required, browsing, this::typedStorageParameters);
    }

    /** A store type without storage parameters has no section and nothing typed in it. */
    private Optional<Properties> typedStorageParameters() {
        if (storageSection == null) {
            return Optional.of(new Properties());
        }
        return storageSection.typedParameters();
    }

    /** {@code null} when the store holds none of the location parameters. */
    private String locationIn(Map<String, Serializable> connectionParameters) {
        for (String key : locationKeys) {
            Serializable location = connectionParameters.get(key);
            if (location != null) {
                return location.toString();
            }
        }
        return null;
    }

    private static boolean isStorageParam(String paramName) {
        return !StorageParamVisibility.groupOf(paramName).isEmpty();
    }

    /**
     * A stand-in for a parameter rendered by another row. The page hides the whole row of the parameter.
     *
     * @param componentId the id given to {@link #getInputComponent}
     */
    protected Panel placeholder(String componentId) {
        EmptyPanel placeholder = new EmptyPanel(componentId);
        placeholder.setVisible(false);
        storagePlaceholders.add(placeholder);
        return placeholder;
    }

    /** The translated tooltip of a parameter row, told apart from the one added by GeoServer. */
    private static final class TranslatedTooltip extends AttributeModifier {

        TranslatedTooltip(IModel<String> text) {
            super(TITLE_ATTRIBUTE, text);
        }
    }

    /**
     * Leaves an options-bearing parameter empty until the user picks one. The {@code storage.*} defaults belong to the
     * {@link StorageParamsPanel}, storing them for the selected backends only.
     */
    @Override
    protected void applyParamDefault(ParamInfo paramInfo, StoreInfo info) {
        if (isStorageParam(paramInfo.getName())) {
            return;
        }
        super.applyParamDefault(paramInfo, info);
        List<Serializable> options = paramInfo.getOptions();
        if (options != null && !options.isEmpty()) {
            info.getConnectionParameters().remove(paramInfo.getName());
        }
    }
}
