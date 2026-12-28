package com.popaspinka.popkawatch

import android.app.Application
import com.popaspinka.popkawatch.ble.PhoneLink
import com.popaspinka.popkawatch.model.AppModel
import com.popaspinka.popkawatch.model.DevFiles
import com.popaspinka.popkawatch.model.Link
import com.popaspinka.popkawatch.model.VoiceJournal
import com.popaspinka.popkawatch.model.Words

class PopkaApp : Application() {
    lateinit var model: AppModel
        private set
    lateinit var link: PhoneLink
        private set

    override fun onCreate() {
        super.onCreate()
        Link.loadPhoneID(getSharedPreferences("PopkaWatch.link", MODE_PRIVATE))
        DevFiles.folder = getExternalFilesDir(null) ?: filesDir
        VoiceJournal.load()
        Words.now.tapToUpdate = getString(R.string.tap_to_update)
        Words.now.noAnswer = getString(R.string.no_answer)
        Words.now.unpaired = getString(R.string.watch_unpaired)
        Words.now.othersWatch = getString(R.string.others_watch)
        Words.now.lowTitle = { p -> getString(R.string.low_battery_title, p) }
        Words.now.lowBody = { h ->
            if (h != null) getString(R.string.low_battery_body_hours, h) else getString(R.string.low_battery_body)
        }
        model = AppModel(this)
        link = PhoneLink(this, model)
        link.start()
    }
}
