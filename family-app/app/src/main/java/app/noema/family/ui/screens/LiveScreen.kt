package app.noema.family.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.data.Envelopes
import app.noema.family.ui.Danger
import app.noema.family.ui.Ink
import app.noema.family.ui.Orange
import app.noema.family.ui.botavatars.BotAvatarState
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RendererCommon
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/** WebRTC set-up shared by all live views. */
private object Rtc {
    val egl: EglBase by lazy { EglBase.create() }
    private var factory: PeerConnectionFactory? = null
    fun factory(context: Context): PeerConnectionFactory = factory ?: run {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
            .createInitializationOptions())
        PeerConnectionFactory.builder()
            .setAudioDeviceModule(JavaAudioDeviceModule.builder(context.applicationContext)
                .setUseHardwareAcousticEchoCanceler(true).setUseHardwareNoiseSuppressor(true).createAudioDeviceModule())
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory().also { factory = it }
    }
}

/**
 * Live video and sound from a room phone, with hold-to-talk. The backend only relays the
 * WebRTC set-up; video flows phone to phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(deviceId: String, title: String, onBack: () -> Unit) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(context.getString(R.string.live_connecting)) }
    var talking by remember { mutableStateOf(false) }
    var micAllowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micAllowed = it }
    val renderer = remember { SurfaceViewRenderer(context) }
    val session = remember { mutableStateOf<LiveSession?>(null) }
    // The stream's shape (width / height, after rotation): the view takes exactly that shape so nothing is cropped.
    var aspect by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(Unit) { if (!micAllowed) micPermission.launch(Manifest.permission.RECORD_AUDIO) }
    DisposableEffect(Unit) {
        renderer.init(Rtc.egl.eglBaseContext, object : RendererCommon.RendererEvents {
            override fun onFirstFrameRendered() {}
            override fun onFrameResolutionChanged(w: Int, h: Int, rotation: Int) {
                if (w > 0 && h > 0) aspect = if (rotation % 180 == 0) w.toFloat() / h else h.toFloat() / w
            }
        })
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        onDispose {
            session.value?.close()
            renderer.release()
        }
    }
    LaunchedEffect(micAllowed) {
        session.value?.close()
        session.value = LiveSession(context, deviceId, renderer, micAllowed) { status = it }.also { it.start() }
    }
    LaunchedEffect(Unit) { AppState.signals.collect { session.value?.onSignal(it) } }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        val isLive = status == context.getString(R.string.live_live)
        TopAppBar(
            title = { Text(title, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back), tint = Color.White)
                }
            },
            actions = {
                Box(Modifier.padding(end = 10.dp)) {
                    NoemaMascot(
                        type = BotAvatarType.DROID,
                        messages = listOf(
                            if (isLive) "Direct peer-to-peer stream active." else "Connecting to the room phone…",
                            "Hold the button below to talk to the room.",
                        ),
                        state = if (isLive) BotAvatarState.DEFAULT else BotAvatarState.WORKING,
                        size = 34.dp,
                        color = Orange,
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView({ renderer }, Modifier.align(Alignment.Center)
                .then(aspect?.let { Modifier.fillMaxWidth().aspectRatio(it, matchHeightConstraintsFirst = it < 1f) } ?: Modifier.fillMaxSize())
                .semantics { contentDescription = context.getString(R.string.live_video_of, title) })
            Text(status, color = Color.White, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(16.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (status == context.getString(R.string.live_live)) Danger else Color(0xAA000000))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite })
        }
        val talkLabel = stringResource(if (talking) R.string.talking else R.string.hold_to_talk)
        Box(
            Modifier.padding(24.dp).fillMaxWidth().height(72.dp).clip(RoundedCornerShape(36.dp))
                .background(if (talking) Orange else Color(0xFF2B2B2B))
                .pointerInput(micAllowed) {
                    detectTapGestures(onPress = {
                        if (!micAllowed) { micPermission.launch(Manifest.permission.RECORD_AUDIO); return@detectTapGestures }
                        talking = true
                        session.value?.talk(true)
                        tryAwaitRelease()
                        talking = false
                        session.value?.talk(false)
                    })
                }
                // TalkBack users can't hold: a double-tap toggles talking instead.
                .semantics {
                    role = Role.Button
                    contentDescription = talkLabel
                    onClick {
                        talking = !talking
                        session.value?.talk(talking)
                        true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(talkLabel, color = if (talking) Ink else Color.White, style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold)
        }
    }
}

private class LiveSession(
    private val context: Context,
    private val deviceId: String,
    private val renderer: SurfaceViewRenderer,
    private val withMic: Boolean,
    private val onStatus: (String) -> Unit,
) {
    private val sessionId = Envelopes.newId("live")
    private val babyId = AppState.ui.value.babyId
    private var pc: PeerConnection? = null
    private var mic: AudioTrack? = null
    private val pendingIce = ArrayList<IceCandidate>()
    private var remoteSet = false
    private val audio = context.getSystemService(AudioManager::class.java)

    suspend fun start() {
        val cfg = runCatching { AppState.api!!.rtcConfig() }.getOrNull()
        val servers = cfg?.optJSONArray("ice_servers")?.let { a ->
            (0 until a.length()).map { i ->
                val s = a.getJSONObject(i)
                val urls = s.getJSONArray("urls").let { u -> (0 until u.length()).map { u.getString(it) } }
                PeerConnection.IceServer.builder(urls).apply {
                    if (!s.isNull("username") && s.has("username")) setUsername(s.getString("username"))
                    if (!s.isNull("credential") && s.has("credential")) setPassword(s.getString("credential"))
                }.createIceServer()
            }
        } ?: listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        val factory = Rtc.factory(context)
        val config = PeerConnection.RTCConfiguration(servers).apply { sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN }
        val conn = factory.createPeerConnection(config, observer()) ?: return
        pc = conn
        conn.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY))
        if (withMic) {
            val track = factory.createAudioTrack("parent-mic", factory.createAudioSource(MediaConstraints()))
            track.setEnabled(false)
            conn.addTrack(track, listOf("parent"))
            mic = track
        } else {
            conn.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY))
        }
        @Suppress("DEPRECATION")
        runCatching { audio.mode = AudioManager.MODE_IN_COMMUNICATION; audio.isSpeakerphoneOn = true }

        conn.createOffer(object : Sdp() {
            override fun onCreateSuccess(desc: SessionDescription) {
                conn.setLocalDescription(object : Sdp() {
                    override fun onSetSuccess() {
                        val sent = AppState.sendLive(Envelopes.signal(babyId, deviceId, sessionId, "offer", sdp = desc.description, talkBack = withMic))
                        if (!sent) onStatus(context.getString(R.string.not_connected))
                    }
                }, desc)
            }
        }, MediaConstraints())
    }

    fun onSignal(m: JSONObject) {
        val p = m.optJSONObject("payload") ?: return
        if (p.optString("session_id") != sessionId) return
        val conn = pc ?: return
        when (p.optString("kind")) {
            "answer" -> conn.setRemoteDescription(object : Sdp() {
                override fun onSetSuccess() {
                    synchronized(pendingIce) {
                        remoteSet = true
                        pendingIce.forEach { conn.addIceCandidate(it) }
                        pendingIce.clear()
                    }
                }
            }, SessionDescription(SessionDescription.Type.ANSWER, p.optString("sdp")))
            "ice" -> p.optJSONObject("candidate")?.let { c ->
                val cand = IceCandidate(c.optString("sdp_mid"), c.optInt("sdp_mline_index"), c.optString("candidate"))
                synchronized(pendingIce) { if (remoteSet) conn.addIceCandidate(cand) else pendingIce += cand }
            }
            "hangup" -> onStatus(context.getString(R.string.live_ended))
        }
    }

    fun talk(on: Boolean) { mic?.setEnabled(on) }

    fun close() {
        AppState.sendLive(Envelopes.signal(babyId, deviceId, sessionId, "hangup"))
        runCatching { pc?.close() }
        pc = null
        @Suppress("DEPRECATION")
        runCatching { audio.mode = AudioManager.MODE_NORMAL; audio.isSpeakerphoneOn = false }
    }

    private fun observer() = object : PeerConnection.Observer {
        override fun onIceCandidate(c: IceCandidate) {
            AppState.sendLive(Envelopes.signal(babyId, deviceId, sessionId, "ice", candidate = JSONObject()
                .put("candidate", c.sdp).put("sdp_mid", c.sdpMid).put("sdp_mline_index", c.sdpMLineIndex)))
        }
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {
            (receiver.track() as? VideoTrack)?.addSink(renderer)
        }
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            onStatus(context.getString(when (newState) {
                PeerConnection.PeerConnectionState.CONNECTED -> R.string.live_live
                PeerConnection.PeerConnectionState.FAILED -> R.string.live_failed
                PeerConnection.PeerConnectionState.DISCONNECTED -> R.string.reconnecting
                else -> R.string.live_connecting
            }))
        }
        override fun onSignalingChange(s: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(b: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {}
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
        override fun onAddStream(s: MediaStream) {}
        override fun onRemoveStream(s: MediaStream) {}
        override fun onDataChannel(d: DataChannel) {}
        override fun onRenegotiationNeeded() {}
    }

    private open class Sdp : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(e: String?) {}
        override fun onSetFailure(e: String?) {}
    }
}
