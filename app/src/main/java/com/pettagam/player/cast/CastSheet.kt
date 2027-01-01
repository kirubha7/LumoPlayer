package com.pettagam.player.cast

import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.pettagam.player.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** "Play on TV": searches the Wi-Fi for TVs and lets the user pick one. */
object CastSheet {

    fun show(activity: AppCompatActivity, onPick: (CastDevice) -> Unit) {
        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.sheet_cast, null)
        dialog.setContentView(view)
        val list = view.findViewById<LinearLayout>(R.id.castList)
        val empty = view.findViewById<TextView>(R.id.castEmpty)
        val scanning = view.findViewById<View>(R.id.castScanning)
        val rescan = view.findViewById<View>(R.id.castRescan)
        rescan.setOnClickListener { CastManager.scan(activity) }

        val current = CastManager.state.value?.device?.id
        val job: Job = activity.lifecycleScope.launch {
            CastManager.devices.combine(CastManager.scanning) { devices, busy -> devices to busy }.collect { (devices, busy) ->
                scanning.visibility = if (busy) View.VISIBLE else View.GONE
                rescan.visibility = if (busy) View.GONE else View.VISIBLE
                empty.visibility = if (devices.isEmpty()) View.VISIBLE else View.GONE
                empty.setText(if (busy) R.string.cast_searching else R.string.cast_none)
                list.removeAllViews()
                for (device in devices) {
                    val row = LayoutInflater.from(activity).inflate(R.layout.item_cast_device, list, false)
                    row.findViewById<TextView>(R.id.castDeviceTitle).text = device.name
                    val kind = activity.getString(
                        if (device is CastDevice.Chromecast) R.string.cast_kind_chromecast else R.string.cast_kind_dlna
                    )
                    row.findViewById<TextView>(R.id.castDeviceKind).text =
                        if (device.model.isNotEmpty() && device.model != kind) "$kind • ${device.model}" else kind
                    row.findViewById<ImageView>(R.id.castDeviceIcon).setImageResource(
                        if (device.id == current) R.drawable.ic_cast_connected else R.drawable.ic_tv
                    )
                    row.setOnClickListener {
                        dialog.dismiss()
                        onPick(device)
                    }
                    list.addView(row)
                }
            }
        }
        dialog.setOnDismissListener { job.cancel() }
        CastManager.scan(activity)
        dialog.show()
    }
}
