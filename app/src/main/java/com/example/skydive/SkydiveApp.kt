package com.example.skydive

import android.app.Application
import com.example.skydive.auth.GlideAccount
import com.example.skydive.data.GlideDiagnostics
import com.example.skydive.data.ReplyInbox
import com.example.skydive.data.SkydivePreferences
import com.example.skydive.lily.LilyAgent
import com.example.skydive.live.GlideLive

class SkydiveApp : Application() {
    lateinit var preferences: SkydivePreferences
        private set
    lateinit var account: GlideAccount
        private set
    lateinit var inbox: ReplyInbox
        private set
    lateinit var diagnostics: GlideDiagnostics
        private set
    lateinit var live: GlideLive
        private set

    lateinit var lily: LilyAgent
        private set

    override fun onCreate() {
        super.onCreate()
        preferences = SkydivePreferences(this)
        account = GlideAccount(this)
        inbox = ReplyInbox(this)
        diagnostics = GlideDiagnostics(this)
        live = GlideLive(
            context = this,
            account = account,
            prefs = preferences,
            inbox = inbox,
            diagnostics = diagnostics,
        )
        lily = LilyAgent(this, skydiveIsLive = { live.state.value.active })
    }
}
