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
package io.tileverse.geoserver.web.storage.migration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.wicket.ajax.AjaxRequestTarget;
import org.apache.wicket.ajax.markup.html.form.AjaxCheckBox;
import org.apache.wicket.markup.html.WebMarkupContainer;
import org.apache.wicket.markup.html.basic.Label;
import org.apache.wicket.markup.html.list.ListItem;
import org.apache.wicket.markup.html.list.ListView;
import org.apache.wicket.markup.html.panel.Panel;
import org.apache.wicket.model.IModel;
import org.apache.wicket.model.ResourceModel;

import io.tileverse.geoserver.web.storage.migration.EnvironmentSetting.Origin;

/**
 * The environment settings read by the migrations, as the server sees them, and the choice to copy the credentials
 * found there into the migrated stores. The values are shown as given: the migrations mask their secrets.
 */
final class EnvironmentPanel extends Panel {

    private static final long serialVersionUID = 1L;

    /** The settings set on the server, by the kind label key of their migration. Loaded again on each request. */
    private final IModel<Map<String, List<EnvironmentSetting>>> environment;

    EnvironmentPanel(
            String id, IModel<Map<String, List<EnvironmentSetting>>> environment, IModel<Boolean> copyCredentials) {
        super(id, environment);
        this.environment = environment;
        add(kindList());
        add(copyCredentialsBox(copyCredentials));
    }

    /**
     * Per kind of migration, under the label of the kind, the table of its settings, or a text saying that none of them
     * is set.
     */
    private ListView<String> kindList() {
        IModel<List<String>> kinds = environment.map(settings -> new ArrayList<>(settings.keySet()));
        return new ListView<>("kinds", kinds) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void populateItem(ListItem<String> item) {
                String kindKey = item.getModelObject();
                String kindText = getString(kindKey, null, kindKey);
                IModel<List<EnvironmentSetting>> settings = environment.map(byKind -> byKind.get(kindKey));
                item.add(new Label("kind", kindText));
                item.add(settingTable(settings));
                item.add(noneLabel(settings));
            }
        };
    }

    private WebMarkupContainer settingTable(IModel<List<EnvironmentSetting>> settings) {
        WebMarkupContainer table = new WebMarkupContainer("table");
        table.add(settingList(settings));
        boolean anySet = !settings.getObject().isEmpty();
        table.setVisible(anySet);
        return table;
    }

    private ListView<EnvironmentSetting> settingList(IModel<List<EnvironmentSetting>> settings) {
        return new ListView<>("settings", settings) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void populateItem(ListItem<EnvironmentSetting> item) {
                EnvironmentSetting setting = item.getModelObject();
                String originText = originText(setting.origin());
                item.add(new Label("name", setting.name()));
                item.add(new Label("value", setting.value()));
                item.add(new Label("origin", originText));
            }
        };
    }

    /** Shown when none of the settings read by a kind of migration is set. */
    private static Label noneLabel(IModel<List<EnvironmentSetting>> settings) {
        Label none = new Label("none", new ResourceModel("EnvironmentPanel.none"));
        boolean noneSet = settings.getObject().isEmpty();
        none.setVisible(noneSet);
        return none;
    }

    /** The box updates its model on each click: the next check or migration reads it. */
    private static AjaxCheckBox copyCredentialsBox(IModel<Boolean> copyCredentials) {
        return new AjaxCheckBox("copyCredentials", copyCredentials) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void onUpdate(AjaxRequestTarget target) {
                // the behavior has already updated the model, and nothing else on the page depends on it
            }
        };
    }

    private String originText(Origin origin) {
        String key = "EnvironmentSetting.Origin." + origin.name();
        return getString(key, null, origin.name());
    }
}
