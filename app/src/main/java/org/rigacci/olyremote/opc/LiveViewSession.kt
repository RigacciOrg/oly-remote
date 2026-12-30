package org.rigacci.olyremote.opc

import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One Live View session: the start sequence, the RTP receiver, the shooting
 * sequences, and the stop or recovery sequence that ends it.
 *
 * Every HTTP command runs on one shared single-thread queue, strictly in order:
 * the camera is driven one command at a time, user actions queue up behind the
 * command in flight, and a new session waits until the previous one's stop
 * sequence is done. The RTP stream has its own thread ([RtpReceiver]).
 *
 * Phases:
 * ```
 * STARTING -> LIVE --takePicture--> SHOOTING -> PREVIEW --exitPreview--> RESUMING -> LIVE
 *               |---startBurst---> BURST --stopBurst--> SHOOTING -> PREVIEW
 *               |---startMovie---> SHOOTING -> RECORDING --stopMovie--> SHOOTING -> LIVE
 *   LIVE --setProp--> LIVE (or, if the camera refuses it twice: RESUMING -> LIVE)
 * any phase --stop() or error--> STOPPING / RECOVERING -> CLOSED
 * ```
 * Listener callbacks arrive on the command thread, except [Listener.onFrame]
 * (receiver thread). [Listener.onClosed] is called exactly once.
 */
class LiveViewSession(
    private val http: OpcHttpClient,
    private val syncTime: Boolean,
    private val listener: Listener,
    private val openSocket: () -> DatagramSocket = ::defaultSocket,
    private val queue: ExecutorService = commandQueue,
    private val streamFirstPacketTimeoutMs: Int = 8_000,
    private val streamSilenceTimeoutMs: Int = 3_000,
    /** Burst length limit sent as upperlimit (Settings), if the camera lists it. */
    private val burstUpperLimit: Int = 200,
    /** Pause between retries of the stop commands. */
    private val retryDelayMs: Long = 500,
) {
    /**
     * COMP_REFERENCE / COMP_READY: Live Composite, taking the reference image and
     * then waiting for the second press; the compositing itself is BULB.
     */
    enum class Phase {
        IDLE, STARTING, LIVE, SHOOTING, BURST, BULB, COMP_REFERENCE, COMP_READY,
        PREVIEW, RECORDING, RESUMING, STOPPING, RECOVERING, CLOSED,
    }

    interface Listener {
        /** Start sequence progress: step [step] of [total] is about to run. */
        fun onProgress(step: Int, total: Int, command: String) {}
        fun onPhase(phase: Phase) {}
        fun onCameraInfo(info: CameraInfo) {}
        fun onCapabilities(caps: Capabilities) {}
        /**
         * A fresh desclist. When returning to Live View the first one has
         * [includeTakeMode] false: takemode is about to be set again, so the widget
         * keeps the app's value until the second desclist confirms it.
         */
        fun onDescList(props: Map<String, PropDesc>, includeTakeMode: Boolean) {}
        fun onLiveViewStarted(funcIds: List<String>, lvqty: String) {}
        /** A complete JPEG; the buffer is only valid during the call. Receiver thread. */
        fun onFrame(frame: JpegFrame) {}
        /**
         * The camera values of the RTP extension header that changed in this frame
         * (receiver thread, only when something changed; also while shooting).
         */
        fun onLiveInfo(info: LiveInfo) {}
        /** Reply to a touch AF (assignafframe): where the frame went, and if it focused. */
        fun onAfAssigned(result: AfResult) {}
        /** releaseafframe did not answer 200 (the frame is gone from the screen anyway). */
        fun onAfReleaseFailed(message: String) {}
        /** The AF part of a touch-shutter reply (starttake&point), for the preview later. */
        fun onShotAf(result: AfResult) {}
        /** Live Composite ended: the stoptake reply's expnum, the exposures composited. */
        fun onCompositeExposures(count: Int) {}
        /** The getrecview image of the shot just taken (JPEG bytes), shown until exitPreview. */
        fun onPreview(jpeg: ByteArray) {}
        /**
         * set_camprop [propname]=[value] failed twice (HTTP status other than 200,
         * or an <errorcode>): Live View is restarted, which reloads every widget.
         */
        fun onSetPropFailed(propname: String, value: String) {}
        /** The desclist after set_camprop reports [actual] instead of [requested]. */
        fun onSetPropNotApplied(propname: String, requested: String, actual: String?) {}
        /** Something failed that does not end the session (e.g. a photo not taken). */
        fun onWarning(message: String) {}
        /**
         * The session is over (back to the menu). [error] is why it ended, null if
         * the user left; [warnings] are failures during the stop/recovery commands.
         */
        fun onClosed(error: String?, warnings: List<String>) {}
    }

    @Volatile
    var phase = Phase.IDLE
        private set

    @Volatile private var cancelRequested = false
    private val closed = AtomicBoolean(false)

    // Only touched on the command thread:
    private var caps: Capabilities? = null
    private var modeChanged = false
    private var lvqty = "0640x0480"
    private var props: Map<String, PropDesc> = emptyMap()
    /** The takemode the app keeps; sent again each time Live View resumes. */
    private var takeMode = "P"
    @Volatile private var receiver: RtpReceiver? = null
    /** Frames are not passed on during and after a burst (screen stays black). */
    @Volatile private var suppressFrames = false

    private class Cancelled : RuntimeException()

    /** Queues the start sequence. */
    fun start() {
        check(phase == Phase.IDLE) { "session already started" }
        setPhase(Phase.STARTING)
        queue.execute(::runStart)
    }

    /**
     * The user leaves Live View. Interrupts the start sequence at the next step
     * if it is still running, then queues the stop sequence.
     */
    fun stop() {
        cancelRequested = true
        queue.execute { teardown(error = null) }
    }

    // ---- user actions (queued; ignored unless the phase allows them) ------------

    /** Single shot: starttake, stopliveview, getrecview -> PREVIEW. */
    fun takePicture() = action(Phase.LIVE) { runSingle(null) }

    /** Tap-to-shot: focus at [point] (lvqty pixels, "0399x0366") and shoot. */
    fun takePictureAt(point: String) = action(Phase.LIVE) { runSingle(point) }

    /** Finger down on the shutter in a continuous drive mode. */
    fun startBurst() = action(Phase.LIVE) { runStartBurst(null) }

    /** Tap-to-shot in a continuous drive mode: finger down at [point]; [stopBurst] on release. */
    fun startBurstAt(point: String) = action(Phase.LIVE) { runStartBurst(point) }

    /**
     * Tap-to-focus at [point] (lvqty pixels): assignafframe. The camera focuses,
     * then answers; [Listener.onAfAssigned] gets where the frame went.
     */
    fun assignAfFrame(point: String) = action(AF_PHASES) {
        val r = try {
            http.get(OpcRequests.assignAfFrame(point), AF_TIMEOUT_MS).requireOk()
        } catch (e: CameraUnreachableException) {
            throw e
        } catch (e: OpcException) {
            OpcLog.w("assignafframe failed: ${e.message}")
            listener.onAfAssigned(AfResult(focused = false, rect = null))
            return@action
        }
        afFrameAssigned = true
        val result = try { AfFrame.parseResult(parseXml(r.command, r.body, "response")) } catch (e: OpcException) { null }
        listener.onAfAssigned(result ?: AfResult(focused = false, rect = null))
    }

    /**
     * Tap-to-focus off (or no longer allowed): releaseafframe. Runs in whatever
     * phase the session is in, so a release is never dropped.
     */
    fun releaseAfFrame() = queue.execute {
        if (closed.get() || cancelRequested) return@execute
        afFrameAssigned = false
        try {
            http.get(OpcRequests.RELEASE_AF_FRAME).requireOk()
        } catch (e: CameraUnreachableException) {
            OpcLog.e("releaseafframe failed: $e")
            teardown(error = e.message ?: e.toString())
        } catch (e: OpcException) {
            OpcLog.w("releaseafframe failed: ${e.message}")
            listener.onAfReleaseFailed(e.message ?: e.toString())
        }
    }

    /** Finger up: queued behind startBurst, so an early release still stops the burst. */
    fun stopBurst() = action(Phase.BURST, ::runStopBurst)

    /**
     * Live Bulb finger down / Live Time first press: starttake&exposuremin=<bulbtimelimit>.
     * The stream keeps running (about 2 frames/s of the picture building up) until [stopBulb].
     */
    fun startBulb() = action(Phase.LIVE, ::runStartBulb)

    /** Live Bulb finger up / Live Time second press: stoptake, wait for the camera to finish, then the preview. */
    fun stopBulb() = action(Phase.BULB, ::runStopBulb)

    /**
     * Live Composite, first press: starttake&exposuremin=180 takes the reference
     * image (no AF; captured: 1.3 s) -> COMP_READY. [abortSpeed]: the shutter speed
     * that cancels it if the session ends in COMP_READY (see [abortComposite]).
     */
    fun startCompReference(abortSpeed: String) = action(Phase.LIVE) {
        compAbortSpeed = abortSpeed
        runCompReference()
    }

    /** Live Composite, second press: the same starttake again; AF, then compositing (BULB). */
    fun startComposite() = action(Phase.COMP_READY, ::runStartComposite)

    /**
     * Live Composite ready, cancelled: OI.Share does it by setting another shutter
     * speed (the camera drops the reference, nothing is saved). The app sets
     * [speed], then livecomp again: back to the first press.
     */
    fun abortComposite(speed: String) = action(Phase.COMP_READY) { runAbortComposite(speed) }

    fun startMovie() = action(Phase.LIVE, ::runStartMovie)

    fun stopMovie() = action(Phase.RECORDING, ::runStopMovie)

    /** Leave the getrecview preview and return to Live View. */
    fun exitPreview() = action(Phase.PREVIEW, ::resumeLiveView)

    /**
     * A widget changed: set_camprop [propname]=[value], then a desclist (except
     * for [NO_DESCLIST]) so every widget reflects the camera. Only in LIVE.
     */
    fun setProp(propname: String, value: String) = action(PROP_PHASES) {
        val ready = phase == Phase.COMP_READY
        runSetProp(propname, value)
        // Live Composite ready: another speed drops the reference (as in OI.Share).
        if (ready && propname == SHUT_SPEED && phase == Phase.COMP_READY) setPhase(Phase.LIVE)
    }

    /**
     * Power zoom, button pressed: telemove (or widemove). The lens keeps moving
     * until [zoomStop]. In Live View only: while recording the camera refuses
     * ctrlzoom (HTTP 520, <errorcode>1004</errorcode>).
     */
    fun zoomStart(tele: Boolean) = queue.execute {
        if (closed.get() || cancelRequested || phase !in ZOOM_PHASES || zoomMoving) return@execute
        zoomMoving = true                  // even if the request fails: "off" is still sent
        try {
            http.get(if (tele) OpcRequests.ZOOM_TELE else OpcRequests.ZOOM_WIDE).requireOk()
        } catch (e: CameraUnreachableException) {
            OpcLog.e("ctrlzoom failed: $e")
            teardown(error = e.message ?: e.toString())
        } catch (e: OpcException) {
            OpcLog.w("ctrlzoom ${if (tele) "telemove" else "widemove"} failed: ${e.message}")
        }
    }

    /** Power zoom, button released: off. Sent whatever the phase, if a move was started. */
    fun zoomStop() = queue.execute {
        if (closed.get()) return@execute
        stopZoomIfMoving()
    }

    /**
     * "off" for a zoom still moving. Runs before any other action and at teardown,
     * so the lens never keeps moving after a lost release. A failure is logged,
     * not fatal: the lens stops anyway at the end of its range.
     */
    private fun stopZoomIfMoving() {
        if (!zoomMoving) return
        zoomMoving = false
        try {
            retried(OpcRequests.ZOOM_OFF)
        } catch (e: CameraUnreachableException) {
            throw e
        } catch (e: OpcException) {
            OpcLog.w("ctrlzoom off failed: ${e.message}")
        }
    }

    private fun action(required: Phase, block: () -> Unit) = action(setOf(required), block)

    private fun action(required: Set<Phase>, block: () -> Unit) {
        queue.execute {
            if (closed.get() || cancelRequested || phase !in required) return@execute
            try {
                stopZoomIfMoving()
                block()
            } catch (e: Exception) {
                OpcLog.e("${phase.name.lowercase()} failed: $e")
                teardown(error = e.message ?: e.toString())
            }
        }
    }

    // ---- start ---------------------------------------------------------------

    private fun runStart() {
        try {
            step(1, OpcRequests.CAMINFO)
            listener.onCameraInfo(parseCamInfo(xml(http.get(OpcRequests.CAMINFO), "caminfo")))

            step(2, OpcRequests.CONNECTMODE)
            val connectMode = parseConnectMode(xml(http.get(OpcRequests.CONNECTMODE), "connectmode"))
            if (connectMode != "private" && connectMode != "OPC") OpcLog.w("Unexpected connect mode \"$connectMode\"")

            step(3, OpcRequests.COMMANDLIST)
            val c = Capabilities(CommandList.parse(xml(http.get(OpcRequests.COMMANDLIST), "oishare")))
            caps = c
            if (c.missingMandatory.isNotEmpty()) {
                throw OpcProtocolException("The camera does not support: " + c.missingMandatory.joinToString(", "))
            }
            listener.onCapabilities(c)

            step(4, OpcRequests.MODE_PLAY)
            modeChanged = true                     // from here on, errors need the recovery sequence
            http.get(OpcRequests.MODE_PLAY).requireOk()

            step(5, "set_utctimediff.cgi")
            if (syncTime && c.canSyncTime) syncClock(warn = true)

            lvqty = chooseLvqty(c.lvqtyValues)
            step(6, OpcRequests.modeRec(lvqty))
            http.get(OpcRequests.modeRec(lvqty)).requireOk()

            step(7, OpcRequests.DESCLIST)
            val first = descList()
            listener.onDescList(first, includeTakeMode = true)
            takeMode = first["takemode"]?.value ?: "P"

            step(8, OpcRequests.setProp("takemode"))
            setTakeMode()
            leaveCameraSelfTimer(first)

            step(9, OpcRequests.DESCLIST)
            props = descList()
            props["takemode"]?.value?.let { takeMode = it }
            listener.onDescList(props, includeTakeMode = true)

            step(10, "exec_takemisc.cgi?com=startliveview")
            startStream()
        } catch (e: Cancelled) {
            OpcLog.i("Start sequence cancelled")   // stop() has queued the stop sequence
        } catch (e: Exception) {
            if (cancelRequested) {
                OpcLog.w("Start failed after cancel: $e")
            } else {
                OpcLog.e("Start failed: $e")
                teardown(error = e.message ?: e.toString())
            }
        }
    }

    private fun step(n: Int, command: String) {
        if (cancelRequested) throw Cancelled()
        listener.onProgress(n, START_STEPS, command)
    }

    /** POST set_camprop takemode with the app's value (skipped if unsupported). */
    private fun setTakeMode() {
        if (caps?.canSet("takemode") == true) {
            postProp("takemode", takeMode)
        } else {
            OpcLog.i("set_camprop takemode not supported: skipped")
        }
    }

    /** A new receiver on a new port, then startliveview -> LIVE. */
    private fun startStream() {
        infoDecoder.reset()                    // a new stream reports every field again
        infoErrorLogged = false
        val r = RtpReceiver(openSocket(), ::onStreamFrame, ::onStreamFailure,
            streamFirstPacketTimeoutMs, streamSilenceTimeoutMs)
        receiver = r
        suppressFrames = false
        r.start()                              // listening before the camera starts sending
        val funcIds = parseFuncIdList(xml(http.get(OpcRequests.startLiveView(r.localPort)), "funcidlist"))
        setPhase(Phase.LIVE)
        OpcLog.i("Live View started: lvqty=$lvqty port=${r.localPort} funcids=$funcIds")
        listener.onLiveViewStarted(funcIds, lvqty)
    }

    // ---- shooting --------------------------------------------------------------

    private fun runSingle(point: String?) {
        setPhase(Phase.SHOOTING)
        receiver?.watchdogPaused = true
        mediaWriting = false
        writingSeen = false
        val failure = startTake(upperLimit = null, point = point)
        if (failure != null) {
            if (takeTimedOut && awaitLateShot()) {
                OpcLog.w("starttake: no reply within ${lastTakeTimeoutMs} ms, but the camera saved a photo; fetching the preview")
                showRecView()
                return
            }
            listener.onWarning("Photo not taken: $failure")
            restartLiveView()
            return
        }
        awaitShotWritten(System.currentTimeMillis())
        showRecView()
    }

    /**
     * starttake timed out: the camera may still be exposing or doing noise
     * reduction (it answers nothing else meanwhile, so the app sends nothing). It
     * is done when the stream shows the writing flag set and cleared again; without
     * the flag, when frames come back after the silence. True when one of the two
     * is seen within the same timeout again, at least [LATE_SHOT_MIN_WAIT_MS].
     */
    private fun awaitLateShot(): Boolean {
        val since = System.currentTimeMillis()
        val deadline = since + maxOf(lastTakeTimeoutMs.toLong(), LATE_SHOT_MIN_WAIT_MS)
        // Silent now (the usual case): any frame from now on means it is back.
        val silent = since - lastFrameAt > BULB_SILENCE_MS
        var resumedAt = 0L
        while (!cancelRequested && !closed.get()) {
            val now = System.currentTimeMillis()
            if (writingSeen && !mediaWriting) return true
            val resumed = if (silent) lastFrameAt > since else silenceEndedAt > since
            if (!writingSeen && resumed) {
                if (resumedAt == 0L) resumedAt = now
                if (now - resumedAt >= SHOT_FLAG_WAIT_MS) return true   // frames back, no flag: a camera without it
            }
            if (now >= deadline) return false
            Thread.sleep(50)
        }
        return false
    }

    /**
     * starttake replies when the shot is taken (after exposure and noise reduction);
     * then the stream resumes with the mntmediainfo "writing" flag set until the
     * card write ends (captured: 0.4-1.1 s). OI.Share waits for that before
     * stopliveview, and so does the app. No flag within [SHOT_FLAG_WAIT_MS]: a
     * camera without it, go on at once. At most [SHOT_WRITE_MAX_MS].
     */
    private fun awaitShotWritten(repliedAt: Long) {
        val deadline = repliedAt + SHOT_WRITE_MAX_MS
        while (!cancelRequested && !closed.get()) {
            val now = System.currentTimeMillis()
            if (writingSeen) {
                if (!mediaWriting) return
            } else if (now > repliedAt + SHOT_FLAG_WAIT_MS) {
                return
            }
            if (now >= deadline) {
                OpcLog.w("shot: card write not reported done; fetching the preview")
                return
            }
            Thread.sleep(50)
        }
    }

    private fun runStartBurst(point: String?) {
        setPhase(Phase.BURST)
        suppressFrames = true
        receiver?.watchdogPaused = true
        val limit = if (caps?.canBurstUpperLimit == true) burstUpperLimit else null
        val failure = startTake(limit, point)
        if (failure != null) {
            listener.onWarning("Burst not taken: $failure")
            retried(OpcRequests.STOP_TAKE, STOP_TAKE_TIMEOUT_MS)   // failing here ends the session
            restartLiveView()
        }
        // Otherwise the burst runs until stopBurst (finger up).
    }

    private fun runStopBurst() {
        setPhase(Phase.SHOOTING)
        retried(OpcRequests.STOP_TAKE, STOP_TAKE_TIMEOUT_MS)
        showRecView()
    }

    private fun runStartBulb() {
        setPhase(Phase.BULB)
        receiver?.watchdogPaused = true          // 0.5 s between frames, then silence while processing
        mediaWriting = false
        writingSeen = false
        bulbStartedAt = System.currentTimeMillis()
        val failure = startTake(upperLimit = null, exposureMin = props[BULB_TIME_LIMIT]?.value?.takeIf { it.isNotEmpty() })
        if (failure != null) {
            listener.onWarning("Bulb not taken: $failure")
            retried(OpcRequests.STOP_TAKE, STOP_TAKE_TIMEOUT_MS)   // failing here ends the session
            restartLiveView()
        }
        // Otherwise the exposure runs until stopBulb (finger up).
    }

    private fun runStopBulb() {
        setPhase(Phase.SHOOTING)
        val stoppedAt = System.currentTimeMillis()
        val r = retried(OpcRequests.STOP_TAKE, STOP_TAKE_TIMEOUT_MS)
        // Live Composite: the reply (after the last exposure, captured ~3 s) counts them.
        val exposures = try { parseXml(r.command, r.body, "response").childText("expnum")?.trim()?.toIntOrNull() } catch (e: OpcException) { null }
        exposures?.let { listener.onCompositeExposures(it) }
        awaitBulbProcessed(stoppedAt, exposureMs = stoppedAt - bulbStartedAt)
        showRecView()
    }

    private fun runCompReference() {
        setPhase(Phase.COMP_REFERENCE)
        receiver?.watchdogPaused = true          // the stream pauses for the reference image
        val failure = startTake(upperLimit = null, exposureMin = COMP_TIME_LIMIT_MIN)
        receiver?.watchdogPaused = false
        if (failure != null) {
            listener.onWarning("Live Composite reference not taken: $failure")
            restartLiveView()
            return
        }
        setPhase(Phase.COMP_READY)               // Live View as usual; the camera holds the reference
    }

    private fun runStartComposite() {
        setPhase(Phase.BULB)
        receiver?.watchdogPaused = true          // one update per composited exposure
        mediaWriting = false
        writingSeen = false
        bulbStartedAt = System.currentTimeMillis()
        val failure = startTake(upperLimit = null, exposureMin = COMP_TIME_LIMIT_MIN)
        if (failure != null) {
            listener.onWarning("Live Composite not started: $failure")
            retried(OpcRequests.STOP_TAKE, STOP_TAKE_TIMEOUT_MS)
            restartLiveView()
        }
        // Otherwise compositing until stopBulb (third press).
    }

    private fun runAbortComposite(speed: String) {
        try {
            postPropRetried(SHUT_SPEED, speed)
            postPropRetried(SHUT_SPEED, LIVE_COMP)
        } catch (e: CameraUnreachableException) {
            throw e
        } catch (e: OpcException) {
            OpcLog.e("Live Composite abort failed: ${e.message}; restarting Live View")
            restartLiveView()
            return
        }
        try {
            props = parseDescList(xml(retried(OpcRequests.DESCLIST), "desclist"))
            listener.onDescList(props, includeTakeMode = true)
        } catch (e: CameraUnreachableException) {
            throw e
        } catch (e: OpcException) {
            OpcLog.w("desclist after the Live Composite abort failed: ${e.message}")
        }
        setPhase(Phase.LIVE)
    }

    /**
     * After stoptake the camera processes the bulb (noise reduction: a dark frame
     * as long as the exposure) with the stream silent. It is done when the stream's
     * mntmediainfo "writing" flag clears (captured: ~5 s after a 3.3 s bulb), or,
     * for a camera without that flag, when frames resume. Bounded by the exposure
     * time again plus [BULB_PROCESS_MARGIN_MS]; the preview is fetched anyway then.
     */
    private fun awaitBulbProcessed(stoppedAt: Long, exposureMs: Long) {
        val deadline = stoppedAt + exposureMs + BULB_PROCESS_MARGIN_MS
        while (System.currentTimeMillis() < deadline && !cancelRequested && !closed.get()) {
            if (writingSeen) {
                if (!mediaWriting) return
            } else {
                val now = System.currentTimeMillis()
                // No flag: frames came back after the processing silence, or the
                // stream never went silent at all (no noise reduction).
                if (framesResumedAfter(stoppedAt)) return
                if (now > stoppedAt + BULB_NO_FLAG_WAIT_MS && now - lastFrameAt < BULB_SILENCE_MS) return
            }
            Thread.sleep(100)
        }
        if (System.currentTimeMillis() >= deadline) OpcLog.w("bulb: processing not reported done; fetching the preview")
    }

    private fun framesResumedAfter(t: Long) = silenceEndedAt > t

    private fun runStartMovie() {
        setPhase(Phase.SHOOTING)
        receiver?.watchdogPaused = true
        try {
            http.get(OpcRequests.START_MOVIE, START_MOVIE_TIMEOUT_MS).requireOk()
        } catch (e: OpcException) {
            listener.onWarning("Recording not started: ${e.message}")
            restartLiveView()
            return
        }
        receiver?.watchdogPaused = false          // the stream continues while recording
        setPhase(Phase.RECORDING)
    }

    private fun runStopMovie() {
        setPhase(Phase.SHOOTING)
        receiver?.watchdogPaused = true
        try {
            retried(OpcRequests.STOP_MOVIE, STOP_MOVIE_TIMEOUT_MS)
        } catch (e: OpcException) {
            throw OpcException("Recording not stopped, the camera may still be recording: ${e.message}", e)
        }
        receiver?.watchdogPaused = false
        setPhase(Phase.LIVE)
    }

    /** starttake; null if the camera answered <take>ok</take>, else what went wrong. */
    private fun startTake(upperLimit: Int?, point: String? = null, exposureMin: String? = null): String? {
        val delay = OpcRequests.shutterDelayMs(props[DRIVE_MODE]?.value) { props[it]?.value }
        val exposure = OpcRequests.takeExposureSeconds(props[SHUT_SPEED]?.value, liveShutSpeed, takeMode)
        val timeout = OpcRequests.startTakeTimeoutMsFor(exposure, delay)
        takeTimedOut = false
        lastTakeTimeoutMs = timeout
        return try {
            val r = http.get(OpcRequests.startTake(upperLimit, point, exposureMin), timeout).requireOk()
            val response = try { parseXml(r.command, r.body, "response") } catch (e: OpcException) { null }
            // A touch shot also reports where it focused (kept for the preview, later).
            if (point != null) response?.let { AfFrame.parseResult(it) }?.let { listener.onShotAf(it) }
            val take = response?.childText("take")
            if (take == "ok") null else "the camera answered take=${take ?: "(missing)"}"
        } catch (e: OpcException) {
            takeTimedOut = e.cause is SocketTimeoutException
            e.message ?: e.toString()
        }
    }

    /** After a shot: stop the stream, fetch the getrecview image -> PREVIEW (or back to Live View). */
    private fun showRecView() {
        suppressFrames = true
        stopStream()
        if (caps?.canGetRecView != true) { resumeLiveView(); return }
        val jpeg = try {
            http.get(OpcRequests.GET_REC_VIEW, GET_REC_VIEW_TIMEOUT_MS).requireOk().body
        } catch (e: OpcException) {
            listener.onWarning("No preview of the shot: ${e.message}")
            resumeLiveView()
            return
        }
        if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) {
            listener.onWarning("No preview of the shot: the camera did not send a JPEG image")
            resumeLiveView()
            return
        }
        listener.onPreview(jpeg)
        setPhase(Phase.PREVIEW)
    }

    /** A shot failed before stopliveview: restart the stream cleanly (decision 1a). */
    private fun restartLiveView() {
        suppressFrames = true
        stopStream()
        resumeLiveView()
    }

    /** stopliveview (with retries; failure ends the session), then stop the receiver. */
    private fun stopStream() {
        retried(OpcRequests.STOP_LIVEVIEW)
        receiver?.stop(waitMs = 500)
        receiver = null
    }

    /**
     * Back to Live View: desclist (all widgets but takemode), set takemode to the
     * app's value, desclist again (takemode too, to check it was applied), then
     * startliveview on a new port.
     */
    private fun resumeLiveView() {
        setPhase(Phase.RESUMING)
        listener.onDescList(descList(), includeTakeMode = false)
        setTakeMode()
        props = descList()
        val actual = props["takemode"]?.value
        if (actual != null && actual != takeMode) {
            listener.onWarning("The camera set takemode $actual instead of $takeMode")
            takeMode = actual
        }
        listener.onDescList(props, includeTakeMode = true)
        startStream()
    }

    // ---- RTP extension header ------------------------------------------------------

    private var infoErrorLogged = false

    // Live Bulb (written by the receiver thread, read by the command thread).
    @Volatile private var mediaWriting = false
    /** The camera reported "writing" during this bulb: wait for it to clear. */
    @Volatile private var writingSeen = false
    @Volatile private var lastFrameAt = 0L
    /** When frames came back after a silence of [BULB_SILENCE_MS]. */
    @Volatile private var silenceEndedAt = 0L
    private var bulbStartedAt = 0L
    /** The stream's current shutter speed (ID 8), e.g. 8" chosen by the camera in A. */
    @Volatile private var liveShutSpeed: String? = null
    /** The last starttake timed out (read timeout), and the timeout it had. */
    @Volatile private var takeTimedOut = false
    @Volatile private var lastTakeTimeoutMs = 0
    /** Live Composite: the speed that cancels a held reference when the session ends in COMP_READY. */
    @Volatile private var compAbortSpeed = "livebulb"

    /** A zoom move was sent and its "off" not yet (command thread only). */
    private var zoomMoving = false
    /** assignafframe succeeded and no releaseafframe since (command thread only). */
    private var afFrameAssigned = false

    /** Last debug-log time of each field, to log at most one change per field per second. */
    private val infoLoggedAt = LongArray(LiveInfoDecoder.MAX_ID + 1)

    private val infoDecoder = LiveInfoDecoder { id, name, raw ->
        if (OpcDebug.trace == null) return@LiveInfoDecoder
        val now = System.currentTimeMillis()
        if (now - infoLoggedAt[id] < 1000) return@LiveInfoDecoder
        infoLoggedAt[id] = now
        val hex = raw.joinToString("") { "%02x".format(it) }.chunked(4).joinToString(" ")
        OpcDebug.emit { it.event(OpcLog.Level.DEBUG, "RTP #$id $name: $hex") }
    }

    /** Receiver thread: the header is decoded on every frame, the image only in LIVE. */
    private fun onStreamFrame(f: JpegFrame) {
        val now = System.currentTimeMillis()
        if (lastFrameAt > 0 && now - lastFrameAt > BULB_SILENCE_MS) silenceEndedAt = now
        lastFrameAt = now
        if (f.extension.isNotEmpty()) {
            val info = try {
                infoDecoder.decode(f.extension)
            } catch (e: RuntimeException) {               // a malformed header never stops the stream
                if (!infoErrorLogged) OpcLog.w("RTP extension header not decoded: $e")
                infoErrorLogged = true                     // once per stream, not 30 times a second
                null
            }
            if (info != null) {
                info.mediaWriting?.let { w -> mediaWriting = w; if (w) writingSeen = true }
                info.shutSpeed?.current?.let { liveShutSpeed = it }   // for the starttake timeout
                listener.onLiveInfo(info)
            }
        }
        if (!suppressFrames) listener.onFrame(f)
    }

    // ---- set_camprop ---------------------------------------------------------------

    private fun runSetProp(propname: String, value: String) {
        try {
            postPropRetried(propname, value)
        } catch (e: CameraUnreachableException) {
            throw e                                     // ends the session
        } catch (e: OpcException) {
            OpcLog.e("set_camprop $propname=$value failed: ${e.message}; restarting Live View")
            listener.onSetPropFailed(propname, value)
            restartLiveView()                           // also undoes the widget's new value
            return
        }
        // Only now: if the set failed, the restart above sends the previous takemode.
        if (propname == "takemode") {
            val photoMode = takeMode
            takeMode = value
            if (value == MOVIE_TAKEMODE && photoMode != MOVIE_TAKEMODE) inheritExposeMovie(photoMode)
        }
        if (propname in NO_DESCLIST) {
            props[propname]?.let { props = props + (propname to it.copy(value = value)) }
            return
        }
        val fresh = try {
            parseDescList(xml(retried(OpcRequests.DESCLIST), "desclist"))
        } catch (e: CameraUnreachableException) {
            throw e
        } catch (e: OpcException) {
            OpcLog.e("desclist after set_camprop $propname failed: ${e.message}; restarting Live View")
            restartLiveView()
            return
        }
        props = fresh
        val actual = fresh[propname]?.value
        if (propname == "takemode" && !actual.isNullOrEmpty()) takeMode = actual
        listener.onDescList(fresh, includeTakeMode = true)
        if (actual != value) {
            OpcLog.w("set_camprop $propname=$value: the camera reports ${actual ?: "(nothing)"}")
            listener.onSetPropNotApplied(propname, value, actual)
        }
    }

    /**
     * The camera's own self-timer drive modes can't be triggered over Wi-Fi: if
     * the camera is in one, switch it to the first drive mode that isn't (in its
     * list order: "normal"), before Live View. The desclist that follows shows
     * the result; a failure is only logged (the shutter then explains).
     */
    private fun leaveCameraSelfTimer(desc: Map<String, PropDesc>) {
        val d = desc[DRIVE_MODE] ?: return
        val current = d.value ?: return
        if (SELF_TIMER !in current || d.readOnly || caps?.canSet(DRIVE_MODE) != true) return
        val target = d.values.firstOrNull { SELF_TIMER !in it } ?: return
        try {
            postPropRetried(DRIVE_MODE, target)
            OpcLog.i("drivemode $current (camera self-timer) changed to $target")
        } catch (e: CameraUnreachableException) {
            throw e
        } catch (e: OpcException) {
            OpcLog.w("set_camprop drivemode=$target failed: ${e.message}")
        }
    }

    /**
     * Into movie mode: keep the photo exposure mode (P/A/S/M) for movies with
     * set_camprop exposemovie, between the takemode set and the desclist; only if
     * the camera can set it and lists [photoMode] among its values. A failure is
     * logged: the camera keeps its own default (the desclist will tell).
     */
    private fun inheritExposeMovie(photoMode: String) {
        val desc = props[EXPOSE_MOVIE] ?: return
        if (desc.readOnly || caps?.canSet(EXPOSE_MOVIE) != true || photoMode !in desc.values) return
        try {
            postPropRetried(EXPOSE_MOVIE, photoMode)
        } catch (e: CameraUnreachableException) {
            throw e
        } catch (e: OpcException) {
            OpcLog.w("set_camprop exposemovie=$photoMode failed: ${e.message}; the camera keeps its default")
        }
    }

    /** [postProp] with [SET_PROP_RETRIES] more attempts [retryDelayMs] apart. */
    private fun postPropRetried(propname: String, value: String) {
        var last: OpcException? = null
        for (attempt in 1..SET_PROP_RETRIES + 1) {
            if (attempt > 1) Thread.sleep(retryDelayMs)
            try {
                postProp(propname, value)
                return
            } catch (e: CameraUnreachableException) {
                throw e
            } catch (e: OpcException) {
                last = e
                OpcLog.w("set_camprop $propname: attempt $attempt of ${SET_PROP_RETRIES + 1} failed: ${e.message}")
            }
        }
        throw last!!
    }

    /**
     * One POST set_camprop. A failure is an HTTP status other than 200 or an
     * <errorcode> in the reply (the camera sends both: 520 + <errorcode>3001</errorcode>).
     */
    private fun postProp(propname: String, value: String) {
        val r = http.post(OpcRequests.setProp(propname), OpcRequests.setPropBody(value), OpcRequests.SET_PROP_CONTENT_TYPE)
        val code = parseErrorCode(r.body)
        if (code != null) throw OpcException("${r.command}: camera error $code (HTTP ${r.code})")
        r.requireOk()
    }

    /**
     * GET with up to [RETRIES] more attempts [retryDelayMs] apart, whatever the
     * failure (timeout, connection error, HTTP status). Throws the last failure.
     */
    private fun retried(request: String, timeoutMs: Int? = null): OpcResponse {
        var last: OpcException? = null
        for (attempt in 1..RETRIES + 1) {
            if (attempt > 1) Thread.sleep(retryDelayMs)
            try {
                return (if (timeoutMs == null) http.get(request) else http.get(request, timeoutMs)).requireOk()
            } catch (e: OpcException) {
                last = e
                OpcLog.w("$request: attempt $attempt of ${RETRIES + 1} failed: ${e.message}")
            }
        }
        throw last!!
    }

    // ---- helpers ---------------------------------------------------------------

    private fun setPhase(p: Phase) {
        phase = p
        listener.onPhase(p)
    }

    private fun descList(): Map<String, PropDesc> =
        parseDescList(xml(http.get(OpcRequests.DESCLIST), "desclist"))

    private fun xml(r: OpcResponse, root: String) = parseXml(r.command, r.requireOk().body, root)

    /** set_utctimediff; its failure is never fatal. */
    private fun syncClock(warn: Boolean): String? {
        return try {
            http.get(OpcRequests.utcTimeDiff()).requireOk()
            null
        } catch (e: CameraUnreachableException) {
            throw e
        } catch (e: OpcException) {
            val msg = "Camera clock not set: ${e.message}"
            OpcLog.w(msg)
            if (warn) listener.onWarning(msg)
            msg
        }
    }

    // ---- stream failure ------------------------------------------------------

    private fun onStreamFailure(e: OpcException) {
        OpcLog.e(e.message ?: e.toString())
        queue.execute { teardown(error = e.message ?: "Live View stream failed") }
    }

    // ---- stop / recovery -------------------------------------------------------

    /**
     * The stop sequence (user left, [error] == null) or the recovery sequence
     * (after an error): stop a running burst or recording, stopliveview, stop the
     * receiver, switch to play, set the clock, switch to play. Every command is
     * attempted even if another fails, except once the camera turns out to be
     * unreachable. Runs on the command thread; only the first call does anything.
     */
    private fun teardown(error: String?) {
        if (!closed.compareAndSet(false, true)) return
        val before = phase
        setPhase(if (error == null) Phase.STOPPING else Phase.RECOVERING)
        val warnings = ArrayList<String>()

        if (modeChanged) {
            var reachable = true
            fun attempt(what: String, block: () -> Unit) {
                if (!reachable) return
                try {
                    block()
                } catch (e: CameraUnreachableException) {
                    reachable = false
                    warnings += "Camera not reachable"
                    OpcLog.w("$what: $e (skipping the remaining commands)")
                } catch (e: Exception) {
                    warnings += e.message ?: "$what failed"
                    OpcLog.w("$what: $e")
                }
            }
            if (zoomMoving) {
                zoomMoving = false
                attempt("ctrlzoom off") { retried(OpcRequests.ZOOM_OFF) }
            }
            if (afFrameAssigned) {             // don't leave the camera with a touch AF point
                afFrameAssigned = false
                attempt("releaseafframe") { http.get(OpcRequests.RELEASE_AF_FRAME).requireOk() }
            }
            when (before) {
                Phase.RECORDING -> attempt("stopmovietake") { retried(OpcRequests.STOP_MOVIE, STOP_MOVIE_TIMEOUT_MS) }
                Phase.BURST, Phase.BULB -> attempt("stoptake") { retried(OpcRequests.STOP_TAKE, STOP_TAKE_TIMEOUT_MS) }
                Phase.COMP_READY -> attempt("Live Composite abort") {   // drop the reference, stay on livecomp
                    postPropRetried(SHUT_SPEED, compAbortSpeed)
                    postPropRetried(SHUT_SPEED, LIVE_COMP)
                }
                else -> {}
            }
            attempt("stopliveview") { retried(OpcRequests.STOP_LIVEVIEW) }
            receiver?.stop(waitMs = 500)      // command thread: let it log its statistics
            attempt("mode=play") { http.get(OpcRequests.MODE_PLAY).requireOk() }
            if (syncTime && caps?.canSyncTime == true) {
                attempt("set_utctimediff") { syncClock(warn = false)?.let { warnings += it } }
            }
            attempt("mode=play") { http.get(OpcRequests.MODE_PLAY).requireOk() }
        }
        receiver?.stop()
        setPhase(Phase.CLOSED)
        OpcLog.i("Session closed" + (error?.let { ": $it" } ?: "") + (if (warnings.isEmpty()) "" else " $warnings"))
        listener.onClosed(error, warnings)
    }

    companion object {
        const val START_STEPS = 10
        /** assignafframe focuses before answering (~240 ms captured); room for a slow AF. */
        const val AF_TIMEOUT_MS = 10_000
        /** Phases in which the power zoom can be moved (not RECORDING: errorcode 1004). */
        val ZOOM_PHASES = setOf(Phase.LIVE)

        /** Extra attempts for stopliveview, stoptake, stopmovietake and the desclist after set_camprop. */
        const val RETRIES = 3
        /** set_camprop is tried once more, [retryDelayMs] later, before restarting Live View. */
        const val SET_PROP_RETRIES = 1
        const val MOVIE_TAKEMODE = "movie"
        const val DRIVE_MODE = "drivemode"
        const val SHUT_SPEED = "shutspeedvalue"
        const val LIVE_COMP = "livecomp"
        /** Live Composite: starttake&exposuremin, minutes (as OI.Share: the camera's 3 h limit, not bulbtimelimit). */
        const val COMP_TIME_LIMIT_MIN = "180"
        /** Phases in which a widget can be set: COMP_READY only for what keeps the reference (the controller decides). */
        val PROP_PHASES = setOf(Phase.LIVE, Phase.COMP_READY)
        /** Phases in which tap-to-focus works. */
        val AF_PHASES = setOf(Phase.LIVE, Phase.COMP_READY)
        /** desclist: the camera's bulb time limit in minutes, sent as starttake&exposuremin. */
        const val BULB_TIME_LIMIT = "bulbtimelimit"
        /** Bulb processing may take the exposure time again (noise reduction) plus this. */
        const val BULB_PROCESS_MARGIN_MS = 15_000L
        /** Without the writing flag, a stream still flowing this long after stoptake means done. */
        const val BULB_NO_FLAG_WAIT_MS = 3_000L
        /** A pause in the stream this long counts as silence (Live Bulb frames come every 0.5 s). */
        const val BULB_SILENCE_MS = 1_500L
        /** After a single shot, the writing flag must show up this soon, else the camera has none. */
        const val SHOT_FLAG_WAIT_MS = 1_000L
        /** starttake timed out: the shortest wait for the camera to finish the shot anyway. */
        const val LATE_SHOT_MIN_WAIT_MS = 20_000L
        /** After a single shot, the longest wait for the card write before stopliveview. */
        const val SHOT_WRITE_MAX_MS = 3_000L
        /** Drive modes containing this are the camera's self-timer modes. */
        const val SELF_TIMER = "selftimer"
        /** Movie exposure mode (P/A/S/M): the movie counterpart of takemode. */
        const val EXPOSE_MOVIE = "exposemovie"
        /** Changes that need no desclist afterwards: they affect no other property. */
        val NO_DESCLIST = setOf("expcomp", "focalvalue", "wbvalue")

        // Read timeouts of the slow commands (starttake: OpcRequests.startTakeTimeoutMs).
        const val STOP_MOVIE_TIMEOUT_MS = 60_000     // the camera finishes the file first (6.9 s seen)
        const val STOP_TAKE_TIMEOUT_MS = 60_000      // a long burst may still be saving to the card
        const val GET_REC_VIEW_TIMEOUT_MS = 30_000
        const val START_MOVIE_TIMEOUT_MS = 10_000

        /** The single, process-wide queue all camera commands go through. */
        val commandQueue: ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "oly-commands").apply { isDaemon = true }
        }

        /** UDP socket on a port chosen by the OS, with a large receive buffer. */
        fun defaultSocket(): DatagramSocket = DatagramSocket(null as SocketAddress?).apply {
            receiveBufferSize = 2 * 1024 * 1024
            bind(InetSocketAddress(0))
        }
    }
}
