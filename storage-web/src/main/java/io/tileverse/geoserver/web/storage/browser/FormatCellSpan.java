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
package io.tileverse.geoserver.web.storage.browser;

import java.util.Optional;

import org.apache.wicket.Component;
import org.apache.wicket.MetaDataKey;
import org.apache.wicket.behavior.Behavior;
import org.apache.wicket.markup.ComponentTag;
import org.apache.wicket.markup.repeater.Item;

/**
 * Lays out the table cell of one format column for one file. A file with values, or still loading, has a cell per
 * column. A file without values has one message, the reason of its rejection or of its failed read: the cell of the
 * first format column spans the format columns, and the other format cells are left out of the row.
 *
 * <p>The first format cell decides for its row, once per render, and the other cells follow its decision. A read may
 * end on another thread while the row is painted. Cells asking the browser one by one could disagree, and the row would
 * be written with too many or too few cells.
 */
final class FormatCellSpan extends Behavior {

    private static final long serialVersionUID = 1L;
    private static final String MESSAGE_CLASS = "gs-storage-browser-message";

    /** Whether a message takes the format cells of a table row: the decision of its first format cell. */
    private static final MetaDataKey<Boolean> MESSAGE_ROW = new MetaDataKey<>() {
        private static final long serialVersionUID = 1L;
    };

    private final BrowserRef ref;
    private final BrowserEntry row;
    private final boolean first;
    private final int columns;

    /**
     * @param first whether the cell is the one of the first format column
     * @param columns the number of format columns
     */
    FormatCellSpan(BrowserRef ref, BrowserEntry row, boolean first, int columns) {
        this.ref = ref;
        this.row = row;
        this.first = first;
        this.columns = columns;
    }

    /** The table configures the cells of a row in their order: the first format cell decides before the others ask. */
    @Override
    public void onConfigure(Component cell) {
        Component tableRow = cell.findParent(Item.class);
        if (first) {
            tableRow.setMetaData(MESSAGE_ROW, showsMessage(ref, row));
        }
        cell.setVisible(first || !isMessageRow(tableRow));
    }

    @Override
    public void onComponentTag(Component cell, ComponentTag tag) {
        Component tableRow = cell.findParent(Item.class);
        if (first && isMessageRow(tableRow)) {
            tag.put("colspan", columns);
            tag.append("class", MESSAGE_CLASS, " ");
        }
    }

    private static boolean isMessageRow(Component tableRow) {
        return Boolean.TRUE.equals(tableRow.getMetaData(MESSAGE_ROW));
    }

    /** Whether the file of {@code row} is read and has no values: one message then takes its format cells. */
    static boolean showsMessage(BrowserRef ref, BrowserEntry row) {
        Optional<FileDetails> details = ref.browser().flatMap(browser -> browser.details(row));
        return details.isPresent() && !(details.get() instanceof FileDetails.Values);
    }
}
