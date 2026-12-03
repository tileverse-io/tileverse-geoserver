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

import org.apache.wicket.AttributeModifier;
import org.apache.wicket.ajax.AjaxRequestTarget;
import org.apache.wicket.ajax.form.AjaxFormChoiceComponentUpdatingBehavior;
import org.apache.wicket.markup.html.panel.Panel;
import org.apache.wicket.model.IModel;
import org.apache.wicket.model.ResourceModel;

import io.tileverse.geoserver.web.storage.NumberParamPanel;
import io.tileverse.geoserver.web.storage.RadioGroupParamPanel;

import io.tileverse.parquetry.geotools.parquet.GeoParquetDataStoreFactory;

/**
 * The layer grouping of a Parquet store, as one button per grouping, and the partition levels below the buttons. The
 * levels show only with the partition grouping, because the store ignores them with the other groupings.
 */
@SuppressWarnings("serial")
class LayerGroupingPanel extends Panel {

    static final String GROUPING_KEY = GeoParquetDataStoreFactory.LAYER_GROUPING.key;

    static final String DEPTH_KEY = GeoParquetDataStoreFactory.PARTITION_DEPTH.key;

    /** The grouping of a store without the parameter. */
    static final String MERGED = "merged";

    static final String PARTITION = "partition";

    /** From the fewest layers to the most, unlike the options of the factory, sorted by GeoServer's page. */
    private static final List<String> GROUPINGS = List.of(MERGED, "file", PARTITION);

    private static final String TOOLTIP_SUFFIX = ".tooltip";

    private final IModel<String> grouping;

    private final NumberParamPanel<Integer> depthField;

    LayerGroupingPanel(String id, IModel<Map<String, Serializable>> connectionParameters) {
        super(id);
        grouping = new GroupingModel(connectionParameters);
        depthField = depthField(new DepthModel(connectionParameters));
        add(groupingButtons());
        add(depthField);
    }

    NumberParamPanel<Integer> depthField() {
        return depthField;
    }

    private RadioGroupParamPanel<String> groupingButtons() {
        IModel<String> label = new ResourceModel(GROUPING_KEY, GROUPING_KEY);
        RadioGroupParamPanel<String> buttons =
                new RadioGroupParamPanel<>("grouping", label, grouping, GROUPINGS, LayerGroupingPanel::choiceLabel);
        buttons.choiceTooltips(LayerGroupingPanel::choiceTooltip);
        buttons.getFormComponent().add(showDepthOnPartition());
        return buttons;
    }

    private NumberParamPanel<Integer> depthField(IModel<Integer> depth) {
        IModel<String> label = new ResourceModel(DEPTH_KEY, DEPTH_KEY);
        NumberParamPanel<Integer> field = new NumberParamPanel<>("depth", depth, label, Integer.class) {
            @Override
            protected void onConfigure() {
                super.onConfigure();
                setVisible(isPartitionSelected());
            }
        };
        field.setMinimum(0);
        field.add(AttributeModifier.replace("title", new ResourceModel(DEPTH_KEY + TOOLTIP_SUFFIX, "")));
        // Ajax can show a hidden field only through its placeholder tag
        field.setOutputMarkupPlaceholderTag(true);
        return field;
    }

    private AjaxFormChoiceComponentUpdatingBehavior showDepthOnPartition() {
        return new AjaxFormChoiceComponentUpdatingBehavior() {
            @Override
            protected void onUpdate(AjaxRequestTarget target) {
                target.add(depthField);
            }
        };
    }

    private boolean isPartitionSelected() {
        return PARTITION.equals(grouping.getObject());
    }

    private static IModel<String> choiceLabel(String grouping) {
        return new ResourceModel(GROUPING_KEY + "." + grouping, grouping);
    }

    private static IModel<String> choiceTooltip(String grouping) {
        return new ResourceModel(GROUPING_KEY + "." + grouping + TOOLTIP_SUFFIX, "");
    }

    /** The stored grouping, or {@link #MERGED} for a store without one, as the factory reads it. */
    private static final class GroupingModel implements IModel<String> {

        private final IModel<Map<String, Serializable>> connectionParameters;

        GroupingModel(IModel<Map<String, Serializable>> connectionParameters) {
            this.connectionParameters = connectionParameters;
        }

        @Override
        public String getObject() {
            Serializable stored = connectionParameters.getObject().get(GROUPING_KEY);
            if (stored == null || stored.toString().isBlank()) {
                return MERGED;
            }
            return stored.toString();
        }

        @Override
        public void setObject(String value) {
            connectionParameters.getObject().put(GROUPING_KEY, value);
        }
    }

    /**
     * The stored partition levels. The store migration saves them as text, and the page writes them back as a number.
     * An empty field leaves the parameter out: the store then splits on all levels.
     */
    private static final class DepthModel implements IModel<Integer> {

        private final IModel<Map<String, Serializable>> connectionParameters;

        DepthModel(IModel<Map<String, Serializable>> connectionParameters) {
            this.connectionParameters = connectionParameters;
        }

        @Override
        public Integer getObject() {
            Serializable stored = connectionParameters.getObject().get(DEPTH_KEY);
            if (stored instanceof Number number) {
                return number.intValue();
            }
            if (stored == null) {
                return null;
            }
            return parse(stored.toString());
        }

        @Override
        public void setObject(Integer value) {
            Map<String, Serializable> parameters = connectionParameters.getObject();
            if (value == null) {
                parameters.remove(DEPTH_KEY);
                return;
            }
            parameters.put(DEPTH_KEY, value);
        }

        /** Text other than a whole number reads as an empty field, as the store would reject it. */
        private static Integer parse(String text) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException notANumber) {
                return null;
            }
        }
    }
}
