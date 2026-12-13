package app.noema.room.live

import android.content.Context
import android.media.AudioManager
import android.util.Log
import app.noema.room.net.Envelopes
import app.noema.room.vision.Frame
import app.noema.room.vision.VisionPipeline
import app.noema.room.vision.copyPlane
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Live video and talk back. The parent app sends a WebRTC `offer` (via the backend);
 * this phone answers, and video + audio then flow phone-to-phone. The camera frames are
 * the same ones the AI is analysing, so monitoring keeps running while someone watches.
 * The parent's voice plays on this phone's speaker (talk back).
 */
class LiveVideo(
    context: Context,
    private val envelopes: Envelopes,
    private val send: (JSONObject) -> Unit,
    private val iceServers: () -> List<PeerConnection.IceServer>,
    private val onActiveChange: (Boolean) -> Unit,
) : VisionPipeline.FrameSink {

    private val app = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val egl: EglBase
    private val factory: PeerConnectionFactory
    private val videoSource: VideoSource
    private val capturer: CapturerObserver
    private val videoTrack: VideoTrack
    private val audioSource: AudioSource
    private val audioTrack: AudioTrack
    private val sessions = ConcurrentHashMap<String, Session>()
    private val audio = app.getSystemService(AudioManager::class.java)
    private var lastFrameNs = 0L

    private class Session(val pc: PeerConnection) {
        var remoteSet = false
        val pendingIce = ArrayList<IceCandidate>()
    }

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app).createInitializationOptions())
        egl = EglBase.create()
        val adm = JavaAudioDeviceModule.builder(app)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        videoSource = factory.createVideoSource(false)
        capturer = videoSource.capturerObserver
        capturer.onCapturerStarted(true)
        videoTrack = factory.createVideoTrack("noema-video", videoSource)
        audioSource = factory.createAudioSource(MediaConstraints())
        audioTrack = factory.createAudioTrack("noema-audio", audioSource)
    }

    val isActive: Boolean get() = sessions.isNotEmpty()

    fun onSignal(payload: JSONObject) = worker.execute {
        val sid = payload.optString("session_id")
        when (payload.optString("kind")) {
            "offer" -> startSession(sid, payload.optString("sdp"))
            "ice" -> payload.optJSONObject("candidate")?.let { c ->
                val cand = IceCandidate(c.optString("sdp_mid"), c.optInt("sdp_mline_index"), c.optString("candidate"))
                sessions[sid]?.let { s -> if (s.remoteSet) s.pc.addIceCandidate(cand) else s.pendingIce += cand }
            }
            "hangup" -> endSession(sid, notify = false)
        }
    }

    private fun startSession(sid: String, sdp: String) {
        endSession(sid, notify = false)
        if (sessions.size >= MAX_VIEWERS) {
            send(envelopes.signal(sid, "hangup"))
            return
        }
        val config = PeerConnection.RTCConfiguration(iceServers()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val pc = factory.createPeerConnection(config, observer(sid)) ?: return
        val session = Session(pc)
        sessions[sid] = session
        pc.addTrack(videoTrack, listOf("noema"))
        pc.addTrack(audioTrack, listOf("noema"))
        updateAudioRouting()

        pc.setRemoteDescription(object : SimpleSdp() {
            override fun onSetSuccess() = worker.execute {
                session.remoteSet = true
                session.pendingIce.forEach { pc.addIceCandidate(it) }
                session.pendingIce.clear()
                pc.createAnswer(object : SimpleSdp() {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        pc.setLocalDescription(object : SimpleSdp() {
                            override fun onSetSuccess() { send(envelopes.signal(sid, "answer", sdp = desc.description)) }
                        }, desc)
                    }
                }, MediaConstraints())
            }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun endSession(sid: String, notify: Boolean) {
        val s = sessions.remove(sid) ?: return
        runCatching { s.pc.close() }
        if (notify) send(envelopes.signal(sid, "hangup"))
        updateAudioRouting()
    }

    private fun updateAudioRouting() {
        val active = sessions.isNotEmpty()
        runCatching {
            audio.mode = if (active) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = active
        }
        onActiveChange(active)
    }

    /** Called by the camera pipeline for every frame; forwarded only while someone is watching. */
    override fun onFrame(frame: Frame) {
        if (sessions.isEmpty()) return
        val now = System.nanoTime()
        if (now - lastFrameNs < FRAME_INTERVAL_NS) return
        lastFrameNs = now
        val w = frame.width
        val h = frame.height
        val buf = JavaI420Buffer.allocate(w, h)
        copyPlane(frame.plane(0), buf.dataY, buf.strideY, 1, w, h)
        copyPlane(frame.plane(1), buf.dataU, buf.strideU, 1, (w + 1) / 2, (h + 1) / 2)
        copyPlane(frame.plane(2), buf.dataV, buf.strideV, 1, (w + 1) / 2, (h + 1) / 2)
        val videoFrame = VideoFrame(buf, frame.rotation, now)
        capturer.onFrameCaptured(videoFrame)
        videoFrame.release()
    }

    fun release() {
        sessions.keys.toList().forEach { endSession(it, notify = true) }
        worker.shutdown()
        runCatching {
            capturer.onCapturerStopped()
            videoTrack.dispose(); audioTrack.dispose(); videoSource.dispose(); audioSource.dispose()
            factory.dispose(); egl.release()
        }
    }

    private fun observer(sid: String) = object : PeerConnection.Observer {
        override fun onIceCandidate(c: IceCandidate) {
            send(envelopes.signal(sid, "ice", candidate = JSONObject()
                .put("candidate", c.sdp).put("sdp_mid", c.sdpMid).put("sdp_mline_index", c.sdpMLineIndex)))
        }
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            Log.i(TAG, "live $sid: $newState")
            if (newState == PeerConnection.PeerConnectionState.FAILED ||
                newState == PeerConnection.PeerConnectionState.CLOSED) worker.execute { endSession(sid, notify = false) }
        }
        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onDataChannel(channel: DataChannel) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {}
    }

    private open class SimpleSdp : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) { Log.w(TAG, "sdp create: $error") }
        override fun onSetFailure(error: String?) { Log.w(TAG, "sdp set: $error") }
    }

    companion object {
        private const val TAG = "NoemaLive"
        private const val MAX_VIEWERS = 3
        private const val FRAME_INTERVAL_NS = 1_000_000_000L / 12
    }
}
