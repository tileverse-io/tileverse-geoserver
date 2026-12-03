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

import org.apache.wicket.markup.html.basic.Label;
import org.apache.wicket.model.LoadableDetachableModel;
import org.geoserver.web.wicket.ParamResourceModel;

/**
 * The text of one format cell for one file, as read by the browser: the value of its column, or the message of a file
 * without values. A file rejected by the store shows the reason, and a file that could not be read shows as unavailable
 * with the reason. The label stays empty once the browser is gone.
 */
final class FormatValue extends Label {

    private static final long serialVersionUID = 1L;

    private final BrowserRef ref;
    private final BrowserEntry row;
    private final FileColumn column;

    FormatValue(String id, BrowserRef ref, BrowserEntry row, FileColumn column) {
        super(id);
        this.ref = ref;
        this.row = row;
        this.column = column;
        setDefaultModel(LoadableDetachableModel.of(this::text));
    }

    private String text() {
        Optional<FileDetails> details = ref.browser().flatMap(browser -> browser.details(row));
        if (details.isEmpty()) {
            return "";
        }
        return textOf(details.get());
    }

    private String textOf(FileDetails details) {
        if (details instanceof FileDetails.Values values) {
            return valueOf(values);
        }
        if (details instanceof FileDetails.Rejected rejected) {
            return rejected.reason();
        }
        if (details instanceof FileDetails.Unavailable unavailable) {
            return unavailableBecause(unavailable.reason());
        }
        throw new IllegalStateException("Unknown details: " + details);
    }

    private String valueOf(FileDetails.Values values) {
        ColumnValue value = values.byColumn().get(column.key());
        return value == null ? "" : value.textIn(getLocale());
    }

    private String unavailableBecause(String reason) {
        ParamResourceModel text = new ParamResourceModel("StorageBrowserPanel.unavailable", this, reason);
        return text.getString();
    }
}
