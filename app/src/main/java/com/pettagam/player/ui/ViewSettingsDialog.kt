package com.pettagam.player.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.pettagam.player.R
import com.pettagam.player.data.Prefs
import com.pettagam.player.data.ViewSettings

/**
 * The "View settings" dialog: view mode, list/grid, sort key and order,
 * which details each video shows, and the advanced options.
 * Nothing changes until Done is pressed.
 */
object ViewSettingsDialog {

    private class Option(val value: Int, val icon: Int, val label: Int)

    private val VIEW_MODES = listOf(
        Option(Prefs.VIEW_ALL_FOLDERS, R.drawable.ic_view_all_folders, R.string.all_folders),
        Option(Prefs.VIEW_FILES, R.drawable.ic_view_files, R.string.files),
        Option(Prefs.VIEW_FOLDERS, R.drawable.ic_view_folders, R.string.folders),
    )

    private val LAYOUTS = listOf(
        Option(0, R.drawable.ic_layout_list, R.string.list),
        Option(1, R.drawable.ic_layout_grid, R.string.grid),
    )

    private val SORT_KEYS = listOf(
        Option(Prefs.SORT_TITLE, R.drawable.ic_sort_title, R.string.sort_title),
        Option(Prefs.SORT_DATE, R.drawable.ic_sort_date, R.string.sort_date),
        Option(Prefs.SORT_PLAYED, R.drawable.ic_sort_played, R.string.sort_played),
        Option(Prefs.SORT_STATUS, R.drawable.ic_sort_status, R.string.sort_status),
        Option(Prefs.SORT_LENGTH, R.drawable.ic_sort_length, R.string.sort_length),
        Option(Prefs.SORT_SIZE, R.drawable.ic_sort_size, R.string.sort_size),
        Option(Prefs.SORT_RESOLUTION, R.drawable.ic_sort_resolution, R.string.sort_resolution),
        Option(Prefs.SORT_PATH, R.drawable.ic_sort_path, R.string.sort_path),
        Option(Prefs.SORT_FRAME_RATE, R.drawable.ic_sort_fps, R.string.sort_frame_rate),
        Option(Prefs.SORT_TYPE, R.drawable.ic_sort_type, R.string.sort_type),
    )

    private val FIELDS = listOf(
        Prefs.FIELD_THUMBNAIL to R.string.field_thumbnail,
        Prefs.FIELD_LENGTH to R.string.field_length,
        Prefs.FIELD_EXTENSION to R.string.field_extension,
        Prefs.FIELD_PLAYED to R.string.field_played,
        Prefs.FIELD_RESOLUTION to R.string.field_resolution,
        Prefs.FIELD_FRAME_RATE to R.string.field_frame_rate,
        Prefs.FIELD_PATH to R.string.field_path,
        Prefs.FIELD_SIZE to R.string.field_size,
        Prefs.FIELD_DATE to R.string.field_date,
    )

    fun show(context: Context, onDone: (ViewSettings) -> Unit) {
        val start = Prefs.viewSettings(context)
        var viewMode = start.viewMode
        var grid = start.grid
        var sortKey = start.sortKey
        var descending = start.descending
        var fields = start.fields

        val root = LayoutInflater.from(context).inflate(R.layout.dialog_view_settings, null)
        val selectedColor = MaterialColors.getColor(root, com.google.android.material.R.attr.colorPrimary)
        val normalColor = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurface)

        fun paint(tile: View, selected: Boolean) {
            val color = if (selected) selectedColor else normalColor
            tile.findViewById<ImageView>(R.id.tileIcon).imageTintList = ColorStateList.valueOf(color)
            tile.findViewById<TextView>(R.id.tileLabel).setTextColor(color)
            tile.isSelected = selected
        }

        /** Adds one tile per option to [row] and keeps exactly one highlighted. */
        fun buildTiles(row: LinearLayout, options: List<Option>, current: () -> Int, onPick: (Int) -> Unit) {
            val tiles = ArrayList<Pair<Option, View>>()
            for (option in options) {
                val tile = LayoutInflater.from(context).inflate(R.layout.item_tile, row, false)
                tile.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                tile.findViewById<ImageView>(R.id.tileIcon).setImageResource(option.icon)
                tile.findViewById<TextView>(R.id.tileLabel).setText(option.label)
                tile.contentDescription = context.getString(option.label)
                row.addView(tile)
                tiles += option to tile
                tile.setOnClickListener {
                    onPick(option.value)
                    for ((o, t) in tiles) paint(t, o.value == current())
                }
            }
            for ((o, t) in tiles) paint(t, o.value == current())
        }

        buildTiles(root.findViewById(R.id.viewModeTiles), VIEW_MODES, { viewMode }) { viewMode = it }
        buildTiles(root.findViewById(R.id.layoutTiles), LAYOUTS, { if (grid) 1 else 0 }) { grid = it == 1 }

        // Sort: two rows of five, sharing one selection.
        val orderGroup = root.findViewById<MaterialButtonToggleGroup>(R.id.orderGroup)
        val ascending = root.findViewById<MaterialButton>(R.id.orderAscending)
        val descendingButton = root.findViewById<MaterialButton>(R.id.orderDescending)
        fun updateOrderLabels() {
            val (up, down) = orderLabels(sortKey)
            ascending.setText(up)
            descendingButton.setText(down)
        }
        val sortTiles = ArrayList<Pair<Option, View>>()
        val rows = listOf<LinearLayout>(root.findViewById(R.id.sortRow1), root.findViewById(R.id.sortRow2))
        SORT_KEYS.forEachIndexed { index, option ->
            val row = rows[index / 5]
            val tile = LayoutInflater.from(context).inflate(R.layout.item_tile, row, false)
            tile.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            tile.findViewById<ImageView>(R.id.tileIcon).setImageResource(option.icon)
            tile.findViewById<TextView>(R.id.tileLabel).setText(option.label)
            row.addView(tile)
            sortTiles += option to tile
            tile.setOnClickListener {
                sortKey = option.value
                for ((o, t) in sortTiles) paint(t, o.value == sortKey)
                updateOrderLabels()
            }
        }
        for ((o, t) in sortTiles) paint(t, o.value == sortKey)
        updateOrderLabels()
        orderGroup.check(if (descending) R.id.orderDescending else R.id.orderAscending)
        orderGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) descending = checkedId == R.id.orderDescending
        }

        // Fields: check boxes in three columns.
        val fieldsGrid = root.findViewById<GridLayout>(R.id.fieldsGrid)
        for ((flag, label) in FIELDS) {
            val box = MaterialCheckBox(context)
            box.setText(label)
            box.isChecked = fields and flag != 0
            box.setOnCheckedChangeListener { _, checked ->
                fields = if (checked) fields or flag else fields and flag.inv()
            }
            fieldsGrid.addView(
                box,
                GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED),
                    GridLayout.spec(GridLayout.UNDEFINED, 1f),
                ).apply { width = 0 },
            )
        }

        // Advanced switches.
        val lengthOverThumb = root.findViewById<MaterialSwitch>(R.id.switchLengthOverThumb)
        val showHidden = root.findViewById<MaterialSwitch>(R.id.switchShowHidden)
        val noMedia = root.findViewById<MaterialSwitch>(R.id.switchNoMedia)
        val androidFolder = root.findViewById<MaterialSwitch>(R.id.switchAndroidFolder)
        lengthOverThumb.isChecked = start.lengthOverThumbnail
        showHidden.isChecked = start.showHidden
        noMedia.isChecked = start.recognizeNoMedia
        androidFolder.isChecked = start.showAndroidFolder

        // Collapsible sections.
        fun expander(header: Int, arrow: Int, body: View) {
            val arrowView = root.findViewById<ImageView>(arrow)
            root.findViewById<View>(header).setOnClickListener {
                val open = body.visibility != View.VISIBLE
                body.visibility = if (open) View.VISIBLE else View.GONE
                arrowView.rotation = if (open) 180f else 0f
            }
        }
        expander(R.id.fieldsHeader, R.id.fieldsArrow, fieldsGrid)
        expander(R.id.advancedHeader, R.id.advancedArrow, root.findViewById(R.id.advancedBox))

        MaterialAlertDialogBuilder(context)
            .setView(root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.done) { _, _ ->
                val result = ViewSettings(
                    viewMode = viewMode,
                    grid = grid,
                    sortKey = sortKey,
                    descending = descending,
                    fields = fields,
                    lengthOverThumbnail = lengthOverThumb.isChecked,
                    showHidden = showHidden.isChecked,
                    recognizeNoMedia = noMedia.isChecked,
                    showAndroidFolder = androidFolder.isChecked,
                )
                Prefs.setViewSettings(context, result)
                onDone(result)
            }
            .show()
    }

    /** The two order buttons read naturally for each kind of sort. */
    private fun orderLabels(sortKey: Int): Pair<Int, Int> = when (sortKey) {
        Prefs.SORT_TITLE, Prefs.SORT_PATH, Prefs.SORT_TYPE -> R.string.order_a_z to R.string.order_z_a
        Prefs.SORT_DATE, Prefs.SORT_PLAYED -> R.string.order_oldest to R.string.order_newest
        Prefs.SORT_LENGTH -> R.string.order_shortest to R.string.order_longest
        Prefs.SORT_SIZE -> R.string.order_smallest to R.string.order_largest
        Prefs.SORT_STATUS -> R.string.order_new_first to R.string.order_watched_first
        else -> R.string.order_lowest to R.string.order_highest
    }
}
