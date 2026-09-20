package com.mcdhanush.syncora

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.livekit.android.LiveKit
import io.livekit.android.audio.ScreenAudioCapturer
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.renderer.SurfaceViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.track.VideoTrack
import io.livekit.android.room.track.LocalAudioTrack
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.LocalVideoTrackOptions
import io.livekit.android.room.track.VideoCaptureParameter
import io.livekit.android.room.track.VideoEncoding
import io.livekit.android.room.participant.VideoTrackPublishDefaults
import io.livekit.android.room.track.screencapture.ScreenCaptureParams
import livekit.org.webrtc.RendererCommon
import livekit.org.webrtc.RtpParameters
import kotlinx.coroutines.launch
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

private sealed interface AppScreen { data object Home : AppScreen; data object Connecting : AppScreen; data class InRoom(val session: SessionResponse) : AppScreen }

class MainActivity : ComponentActivity() {
    private lateinit var liveKitRoom: Room
    private var screen by mutableStateOf<AppScreen>(AppScreen.Home)
    private var remoteVideo by mutableStateOf<VideoTrack?>(null)
    private var microphoneOn by mutableStateOf(false)
    private var sharing by mutableStateOf(false)
    private var screenAudioCapturer: ScreenAudioCapturer? = null
    private var microphoneWasOnBeforeShare = false
    private var chatClient:RoomChatClient?=null
    private var chatMessages by mutableStateOf<List<ChatMessage>>(emptyList())
    private var chatConnected by mutableStateOf(false)
    private var pendingRoomId by mutableStateOf<String?>(null)
    private var pendingInvite by mutableStateOf<String?>(null)
    private val api by lazy { Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL).addConverterFactory(GsonConverterFactory.create()).build().create(SyncoraApi::class.java) }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val screenCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) return@registerForActivityResult
        lifecycleScope.launch { runCatching { startScreenShareWithAudio(result.data!!) }.onFailure { showError(it) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        liveKitRoom = LiveKit.create(applicationContext)
        liveKitRoom.localParticipant.screenShareTrackCaptureDefaults = LocalVideoTrackOptions(isScreencast=true,captureParams=VideoCaptureParameter(1280,720,30,true))
        liveKitRoom.localParticipant.screenShareTrackPublishDefaults = VideoTrackPublishDefaults(videoEncoding=VideoEncoding(1_500_000,30),simulcast=false,videoCodec="vp8",degradationPreference=RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE)
        permissions.launch(Manifest.permission.RECORD_AUDIO)
        readInvite(intent)
        lifecycleScope.launch { liveKitRoom.events.collect { event ->
            when (event) {
                is RoomEvent.TrackSubscribed -> if (event.track is VideoTrack) remoteVideo = event.track as VideoTrack
                is RoomEvent.TrackUnsubscribed -> if (event.track == remoteVideo) remoteVideo = null
                is RoomEvent.Disconnected -> { sharing = false; microphoneOn = false }
                else -> Unit
            }
        } }
        setContent { SyncoraTheme { AnimatedContent(targetState=screen,transitionSpec={fadeIn(tween(220))+slideInHorizontally(tween(260)){it/10} togetherWith fadeOut(tween(160))},label="screen transition"){current->when(current){
            AppScreen.Home -> HomeScreen(pendingRoomId != null, ::startSession)
            AppScreen.Connecting -> ConnectingScreen()
            is AppScreen.InRoom -> NativeRoomScreen(current.session, liveKitRoom, remoteVideo, microphoneOn, sharing, chatMessages, chatConnected, ::sendChat, ::copyRoomCode, ::copyInvite, ::shareInvite, ::toggleMicrophone, ::toggleScreenShare, ::leaveRoom)
        }} } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); readInvite(intent) }
    private fun readInvite(intent: Intent) { intent.data?.let { uri -> pendingRoomId = uri.pathSegments.getOrNull(1); pendingInvite = uri.getQueryParameter("invite") } }

    private fun startSession(roomName: String, displayName: String, enteredCode: String?) = lifecycleScope.launch {
        screen = AppScreen.Connecting
        runCatching {
            val entered = enteredCode?.trim().orEmpty()
            val parsed = if (entered.startsWith("http://") || entered.startsWith("https://")) {
                val uri = Uri.parse(entered)
                uri.pathSegments.getOrNull(1)?.let { it to uri.getQueryParameter("invite").orEmpty() }
            } else if (":" in entered) entered.substringBefore(":") to entered.substringAfter(":") else null
            val joinId = pendingRoomId ?: parsed?.first
            val joinInvite = pendingInvite ?: parsed?.second
            if (enteredCode != null && (joinId.isNullOrBlank() || joinInvite.isNullOrBlank())) error("Enter the complete room code or invite link")
            val session = if (joinId != null && joinInvite != null) api.joinRoom(joinId, JoinRoomRequest(displayName, joinInvite)) else api.createRoom(CreateRoomRequest(roomName, displayName))
            liveKitRoom.connect(session.livekit.url, session.livekit.token)
            chatMessages=emptyList();chatClient?.close();chatClient=RoomChatClient(session,{connected->runOnUiThread{chatConnected=connected}},{message->runOnUiThread{chatMessages=(chatMessages+message).takeLast(100)}}).also{it.connect()}
            screen = AppScreen.InRoom(session)
        }.onFailure { screen = AppScreen.Home; showError(it) }
    }

    private fun toggleMicrophone() = lifecycleScope.launch { runCatching { liveKitRoom.localParticipant.setMicrophoneEnabled(!microphoneOn) }.onSuccess { microphoneOn = !microphoneOn }.onFailure(::showError) }
    private fun toggleScreenShare(session: SessionResponse) = lifecycleScope.launch {
        if (sharing) { stopScreenShareAudio(); liveKitRoom.localParticipant.setScreenShareEnabled(false); runCatching { api.releasePresenter(session.room.id, bearer(session)) }; sharing = false }
        else runCatching { api.claimPresenter(session.room.id, bearer(session)) }.onSuccess { val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager; screenCapture.launch(manager.createScreenCaptureIntent()) }.onFailure(::showError)
    }
    private suspend fun startScreenShareWithAudio(data: Intent) {
        microphoneWasOnBeforeShare = microphoneOn
        liveKitRoom.localParticipant.setScreenShareEnabled(true, ScreenCaptureParams(data))
        sharing = true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "Device audio sharing requires Android 10 or newer", Toast.LENGTH_LONG).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Microphone permission is required to share device audio", Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            ContextCompat.startForegroundService(this, Intent(this, ScreenAudioService::class.java))
            liveKitRoom.localParticipant.setMicrophoneEnabled(true)
            microphoneOn = true
            val screenTrack = liveKitRoom.localParticipant.getTrackPublication(Track.Source.SCREEN_SHARE)?.track as? LocalVideoTrack
                ?: error("Screen track was not ready")
            val audioTrack = liveKitRoom.localParticipant.getTrackPublication(Track.Source.MICROPHONE)?.track as? LocalAudioTrack
                ?: error("Audio track was not ready")
            screenAudioCapturer = ScreenAudioCapturer.createFromScreenShareTrack(screenTrack)
                ?: error("Device audio capture could not start")
            screenAudioCapturer?.gain = 0.8f
            audioTrack.setAudioBufferCallback(screenAudioCapturer!!)
        }.onSuccess {
            Toast.makeText(this, "Screen and device audio are being shared", Toast.LENGTH_SHORT).show()
        }.onFailure {
            stopScreenShareAudio()
            Toast.makeText(this, "Screen is sharing, but device audio could not start", Toast.LENGTH_LONG).show()
        }
    }
    private suspend fun stopScreenShareAudio() {
        (liveKitRoom.localParticipant.getTrackPublication(Track.Source.MICROPHONE)?.track as? LocalAudioTrack)?.setAudioBufferCallback(null)
        screenAudioCapturer?.releaseAudioResources()
        screenAudioCapturer = null
        if (!microphoneWasOnBeforeShare) {
            liveKitRoom.localParticipant.setMicrophoneEnabled(false)
            microphoneOn = false
        }
        stopService(Intent(this, ScreenAudioService::class.java))
    }
    private fun sendChat(text:String){chatClient?.send(text)}
    private fun leaveRoom(session: SessionResponse) = lifecycleScope.launch { stopScreenShareAudio();chatClient?.close();chatClient=null;chatMessages=emptyList(); if (session.participant.role == "host") runCatching { api.endRoom(session.room.id, bearer(session)) }; liveKitRoom.disconnect(); remoteVideo = null; screen = AppScreen.Home }
    private fun bearer(session: SessionResponse) = "Bearer ${session.sessionToken}"
    private fun inviteUrl(session: SessionResponse) = "${BuildConfig.WEB_BASE_URL}/join/${session.room.id}?invite=${session.inviteToken}"
    private fun copyRoomCode(session: SessionResponse) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Syncora room code", "${session.room.id}:${session.inviteToken}"))
        Toast.makeText(this, "Room code copied", Toast.LENGTH_SHORT).show()
    }
    private fun copyInvite(session: SessionResponse) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Syncora invite", inviteUrl(session)))
        Toast.makeText(this, "Invite link copied", Toast.LENGTH_SHORT).show()
    }
    private fun shareInvite(session: SessionResponse) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Join ${session.room.name} on Syncora")
            putExtra(Intent.EXTRA_TEXT, "Join my Syncora room: ${inviteUrl(session)}")
        }
        startActivity(Intent.createChooser(send, "Share room invite"))
    }
    private fun showError(error: Throwable) { Toast.makeText(this, error.message ?: "Something went wrong", Toast.LENGTH_LONG).show() }
    override fun onDestroy() { screenAudioCapturer?.releaseAudioResources();chatClient?.close();stopService(Intent(this, ScreenAudioService::class.java)); liveKitRoom.disconnect(); super.onDestroy() }
}

@Composable private fun SyncoraTheme(content: @Composable () -> Unit) { MaterialTheme(colorScheme=darkColorScheme(background=Color(0xFF080808),surface=Color(0xFF111111),surfaceVariant=Color(0xFF181818),primary=Color(0xFFF7F7F5),onPrimary=Color.Black,onBackground=Color(0xFFF7F7F5),onSurface=Color(0xFFF7F7F5),onSurfaceVariant=Color(0xFFB5B5B5),outline=Color(0xFF4A4A4A),error=Color(0xFFFFB4AB)),typography=Typography(bodyLarge=MaterialTheme.typography.bodyLarge.copy(color=Color(0xFFF7F7F5)),bodyMedium=MaterialTheme.typography.bodyMedium.copy(color=Color(0xFFB5B5B5)),titleLarge=MaterialTheme.typography.titleLarge.copy(fontWeight=FontWeight.Bold,color=Color(0xFFF7F7F5))),content=content) }

@Composable private fun Brand(compact: Boolean = false) { Row(verticalAlignment=Alignment.CenterVertically){Image(painterResource(R.drawable.syncora_logo),"Syncora logo",Modifier.size(if(compact)32.dp else 40.dp),contentScale=ContentScale.Fit);Spacer(Modifier.width(10.dp));Text("Syncora",color=Color(0xFFF7F7F5),fontSize=if(compact)18.sp else 22.sp,fontWeight=FontWeight.Bold)} }

@Composable private fun ConnectingScreen(){val pulse=rememberInfiniteTransition(label="connecting");val scale by pulse.animateFloat(0.94f,1.04f,infiniteRepeatable(tween(750,easing=FastOutSlowInEasing),RepeatMode.Reverse),label="logo pulse");Column(Modifier.fillMaxSize().background(Color(0xFF080808)).navigationBarsPadding(),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){Image(painterResource(R.drawable.syncora_logo),"Syncora",Modifier.size(72.dp).scale(scale));Spacer(Modifier.height(22.dp));Text("Opening your room…",color=Color(0xFFF7F7F5),fontSize=18.sp,fontWeight=FontWeight.SemiBold);Spacer(Modifier.height(8.dp));Text("Connecting securely",color=Color(0xFFB5B5B5));Spacer(Modifier.height(24.dp));LinearProgressIndicator(Modifier.width(150.dp).height(3.dp).clip(RoundedCornerShape(50)),color=Color.White,trackColor=Color(0xFF292929))} }

@Composable private fun HomeScreen(deepLinkJoining: Boolean, submit: (String,String,String?)->Unit) {
    var manualJoin by remember { mutableStateOf(false) }; val joining=deepLinkJoining||manualJoin
    var room by remember { mutableStateOf("Movie night") }; var name by remember { mutableStateOf("") }; var roomCode by remember { mutableStateOf("") }
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color(0xFF292929),Color(0xFF080808)),radius=900f))){
        val screenWidth=maxWidth; val screenHeight=maxHeight; val wide=screenWidth>=700.dp
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())){
            Row(Modifier.fillMaxWidth().statusBarsPadding().height(72.dp).border(0.5.dp,Color(0xFF292929)).padding(horizontal=if(screenWidth<360.dp)14.dp else 24.dp),verticalAlignment=Alignment.CenterVertically){Brand();Spacer(Modifier.weight(1f));if(screenWidth>=390.dp)Surface(color=Color.Transparent,shape=RoundedCornerShape(50),border=androidx.compose.foundation.BorderStroke(1.dp,Color(0xFF3A3A3A))){Text("WATCH TOGETHER",Modifier.padding(horizontal=12.dp,vertical=7.dp),fontSize=10.sp,color=Color.LightGray,letterSpacing=1.sp)}}
            if(wide) Row(Modifier.fillMaxWidth().padding(48.dp),horizontalArrangement=Arrangement.spacedBy(64.dp),verticalAlignment=Alignment.CenterVertically){Hero(joining,Modifier.weight(1f));StartCard(joining,deepLinkJoining,room,roomCode,name,{room=it},{roomCode=it},{name=it},{submit(room,name,if(manualJoin)roomCode else null)},{manualJoin=it},Modifier.widthIn(max=430.dp))}
            else Column(Modifier.fillMaxWidth().padding(horizontal=if(screenWidth<360.dp)14.dp else 22.dp,vertical=if(screenHeight<650.dp)28.dp else 52.dp),horizontalAlignment=Alignment.CenterHorizontally){Hero(joining,compact=screenWidth<360.dp);Spacer(Modifier.height(34.dp));StartCard(joining,deepLinkJoining,room,roomCode,name,{room=it},{roomCode=it},{name=it},{submit(room,name,if(manualJoin)roomCode else null)},{manualJoin=it},Modifier.fillMaxWidth())}
        }
    }
}

@Composable private fun Hero(joining:Boolean,modifier:Modifier=Modifier,compact:Boolean=false){Column(modifier,horizontalAlignment=Alignment.CenterHorizontally){Text("YOUR ROOM. YOUR PEOPLE.",fontSize=10.sp,letterSpacing=2.sp,color=Color.Gray);Spacer(Modifier.height(18.dp));AnimatedContent(joining,transitionSpec={fadeIn(tween(220))+slideInVertically{it/5} togetherWith fadeOut(tween(140))+slideOutVertically{it/5}},label="hero text"){isJoining->Text(if(isJoining)"Join your\nfriends." else "Watch anything.\nTogether.",fontSize=if(compact)38.sp else 46.sp,lineHeight=if(compact)38.sp else 44.sp,fontWeight=FontWeight.Bold,textAlign=TextAlign.Center)};Spacer(Modifier.height(16.dp));Text("Share your screen, talk, and stay close—wherever everyone happens to be.",color=Color(0xFFA0A0A0),textAlign=TextAlign.Center,lineHeight=22.sp)} }

@Composable private fun StartCard(joining:Boolean,deepLinkJoining:Boolean,room:String,roomCode:String,name:String,setRoom:(String)->Unit,setRoomCode:(String)->Unit,setName:(String)->Unit,submit:()->Unit,setJoining:(Boolean)->Unit,modifier:Modifier){val fieldColors=OutlinedTextFieldDefaults.colors(focusedTextColor=Color.White,unfocusedTextColor=Color.White,focusedLabelColor=Color.White,unfocusedLabelColor=Color(0xFFB5B5B5),cursorColor=Color.White,focusedBorderColor=Color(0xFFAAAAAA),unfocusedBorderColor=Color(0xFF4A4A4A),focusedContainerColor=Color(0xFF080808),unfocusedContainerColor=Color(0xFF080808));Surface(modifier.animateContentSize(tween(280,easing=FastOutSlowInEasing)),shape=RoundedCornerShape(18.dp),color=Color(0xF2111111),contentColor=Color(0xFFF7F7F5),border=androidx.compose.foundation.BorderStroke(1.dp,Color(0xFF383838)),shadowElevation=18.dp){Column(Modifier.padding(22.dp)){AnimatedContent(joining,label="card heading"){Text(if(it)"Join the room" else "Start a room",color=Color.White,fontSize=19.sp,fontWeight=FontWeight.Bold)};Spacer(Modifier.height(14.dp));AnimatedContent(targetState=joining,transitionSpec={fadeIn(tween(180)) togetherWith fadeOut(tween(120))},label="room input"){isJoining->if(isJoining&&!deepLinkJoining)OutlinedTextField(roomCode,setRoomCode,Modifier.fillMaxWidth(),label={Text("Room code or invite link")},singleLine=true,shape=RoundedCornerShape(10.dp),colors=fieldColors)else if(!isJoining)OutlinedTextField(room,setRoom,Modifier.fillMaxWidth(),label={Text("Room name")},singleLine=true,shape=RoundedCornerShape(10.dp),colors=fieldColors)};Spacer(Modifier.height(10.dp));OutlinedTextField(name,setName,Modifier.fillMaxWidth(),label={Text("Your name")},singleLine=true,shape=RoundedCornerShape(10.dp),colors=fieldColors);Spacer(Modifier.height(16.dp));Button(submit,enabled=name.isNotBlank()&&if(joining)deepLinkJoining||roomCode.isNotBlank() else room.isNotBlank(),modifier=Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(10.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFF7F7F5),contentColor=Color(0xFF080808),disabledContainerColor=Color(0xFF303030),disabledContentColor=Color(0xFFAAAAAA))){AnimatedContent(joining,label="submit label"){Text(if(it)"Join room" else "Create room",color=if(name.isNotBlank()&&(if(joining)deepLinkJoining||roomCode.isNotBlank() else room.isNotBlank()))Color(0xFF080808) else Color(0xFFAAAAAA),fontWeight=FontWeight.Bold)};Spacer(Modifier.width(8.dp));Icon(Icons.Default.ArrowForward,null,Modifier.size(18.dp))};if(!deepLinkJoining){Spacer(Modifier.height(8.dp));TextButton({setJoining(!joining)},Modifier.fillMaxWidth(),colors=ButtonDefaults.textButtonColors(contentColor=Color(0xFFF0F0F0))){Text(if(joining)"Create a new room" else "Join with a room code",fontWeight=FontWeight.SemiBold)}};Text("No account needed. Rooms expire automatically.",Modifier.fillMaxWidth(),textAlign=TextAlign.Center,fontSize=11.sp,color=Color(0xFF9A9A9A))}}}

@Composable private fun NativeRoomScreen(session: SessionResponse, room: Room, track: VideoTrack?, mic: Boolean, sharing: Boolean, messages:List<ChatMessage>,chatConnected:Boolean,sendChat:(String)->Unit,copyRoomCode:(SessionResponse)->Unit, copyInvite:(SessionResponse)->Unit, shareInvite:(SessionResponse)->Unit, toggleMic:()->Unit, toggleShare:(SessionResponse)->Unit, leave:(SessionResponse)->Unit) {
    val activity=LocalContext.current as Activity
    var landscape by remember { mutableStateOf(false) };var fill by remember { mutableStateOf(false) };var fullscreen by remember { mutableStateOf(false) };var floatingMenu by remember { mutableStateOf(false) };var showChat by remember { mutableStateOf(false) }
    fun toggleLandscape(){landscape=!landscape;activity.requestedOrientation=if(landscape)ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED}
    fun toggleFullscreen(){fullscreen=!fullscreen;WindowInsetsControllerCompat(activity.window,activity.window.decorView).apply{if(fullscreen){systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE;hide(WindowInsetsCompat.Type.systemBars())}else show(WindowInsetsCompat.Type.systemBars())}}
    DisposableEffect(Unit){onDispose{activity.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;WindowInsetsControllerCompat(activity.window,activity.window.decorView).show(WindowInsetsCompat.Type.systemBars())}}
    Column(Modifier.fillMaxSize().background(Color(0xFF080808))){
        if(!fullscreen)Row(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp).border(0.5.dp,Color(0xFF292929)).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){Brand(true);Spacer(Modifier.width(8.dp));Box(Modifier.width(1.dp).height(24.dp).background(Color(0xFF333333)));Spacer(Modifier.width(8.dp));Text(session.room.name,Modifier.weight(1f),color=Color.White,maxLines=1);IconButton({copyRoomCode(session)},colors=IconButtonDefaults.iconButtonColors(contentColor=Color.White)){Icon(Icons.Default.Pin,"Copy room code",Modifier.size(19.dp))};IconButton({copyInvite(session)},colors=IconButtonDefaults.iconButtonColors(contentColor=Color.White)){Icon(Icons.Default.ContentCopy,"Copy invite link",Modifier.size(19.dp))};IconButton({shareInvite(session)},colors=IconButtonDefaults.iconButtonColors(contentColor=Color.White)){Icon(Icons.Default.Share,"Share invite",Modifier.size(20.dp))} }
        Box(Modifier.fillMaxWidth().weight(1f).then(if(fullscreen)Modifier else Modifier.padding(10.dp).clip(RoundedCornerShape(14.dp))).background(Color(0xFF101010)),contentAlignment=Alignment.Center){
            if(track==null)Column(horizontalAlignment=Alignment.CenterHorizontally){Surface(shape=RoundedCornerShape(18.dp),color=Color.White){Icon(Icons.Default.PresentToAll,null,Modifier.padding(17.dp).size(30.dp),tint=Color.Black)};Spacer(Modifier.height(18.dp));Text(if(sharing)"You’re sharing your screen" else "Nothing is being shared",fontSize=20.sp,fontWeight=FontWeight.Bold);Spacer(Modifier.height(7.dp));Text(if(sharing)"Viewers can see your screen." else "Start sharing when everyone is ready.",color=Color.Gray)}else VideoRenderer(room,track,fill)
            if(fullscreen){IconButton({floatingMenu=!floatingMenu},Modifier.align(Alignment.TopEnd).padding(12.dp).background(Color(0xC4080808),RoundedCornerShape(50)),colors=IconButtonDefaults.iconButtonColors(contentColor=Color.White)){Icon(Icons.Default.MoreVert,"Fullscreen controls")};if(floatingMenu)Surface(Modifier.align(Alignment.TopEnd).padding(top=66.dp,end=12.dp).width(190.dp),shape=RoundedCornerShape(12.dp),color=Color(0xF2111111),border=androidx.compose.foundation.BorderStroke(1.dp,Color(0xFF444444)),shadowElevation=16.dp){Column(Modifier.padding(8.dp)){FloatingAction(Icons.Default.Message,"Chat"){showChat=true;floatingMenu=false};FloatingAction(if(fill)Icons.Default.FitScreen else Icons.Default.AspectRatio,if(fill)"Fit video" else "Fill screen"){fill=!fill;floatingMenu=false};FloatingAction(Icons.Default.ScreenRotation,if(landscape)"Auto rotate" else "Landscape"){toggleLandscape();floatingMenu=false};FloatingAction(Icons.Default.FullscreenExit,"Exit fullscreen"){floatingMenu=false;toggleFullscreen()}}};if(showChat)ChatPanel(messages,chatConnected,sendChat,{showChat=false},Modifier.align(Alignment.CenterEnd).fillMaxHeight().widthIn(min=280.dp,max=380.dp))}
        }
        if(!fullscreen)Surface(color=Color(0xFF0D0D0D),tonalElevation=8.dp){Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).navigationBarsPadding().padding(12.dp),horizontalArrangement=Arrangement.spacedBy(9.dp,Alignment.CenterHorizontally)){ControlButton(Icons.Default.Message,"Chat",{showChat=true});ControlButton(Icons.Default.ScreenRotation,if(landscape)"Auto rotate" else "Landscape",::toggleLandscape);ControlButton(if(fill)Icons.Default.FitScreen else Icons.Default.AspectRatio,if(fill)"Fit" else "Fill",{fill=!fill});ControlButton(Icons.Default.Fullscreen,"Fullscreen",::toggleFullscreen);ControlButton(Icons.Default.Pin,"Copy code",{copyRoomCode(session)});ControlButton(Icons.Default.Share,"Invite",{shareInvite(session)});ControlButton(if(mic)Icons.Default.MicOff else Icons.Default.Mic,if(mic)"Mute" else "Mic",toggleMic);ControlButton(if(sharing)Icons.Default.StopScreenShare else Icons.Default.PresentToAll,if(sharing)"Stop" else "Share",{toggleShare(session)});ControlButton(Icons.Default.ExitToApp,"Exit",{leave(session)},true)}}
        if(showChat&&!fullscreen)ChatPanel(messages,chatConnected,sendChat,{showChat=false},Modifier.fillMaxWidth().heightIn(max=420.dp))
    }
}

@Composable private fun ControlButton(icon:androidx.compose.ui.graphics.vector.ImageVector,label:String,action:()->Unit,danger:Boolean=false){val content=if(danger)Color(0xFFFFBDBD) else Color.White;OutlinedButton(action,shape=RoundedCornerShape(10.dp),border=androidx.compose.foundation.BorderStroke(1.dp,if(danger)Color(0xFF704040) else Color(0xFF4A4A4A)),colors=ButtonDefaults.outlinedButtonColors(contentColor=content,containerColor=Color(0xFF171717))){Icon(icon,label,Modifier.size(18.dp),tint=content);Spacer(Modifier.width(7.dp));Text(label,color=content,fontWeight=FontWeight.SemiBold)}}

@Composable private fun FloatingAction(icon:androidx.compose.ui.graphics.vector.ImageVector,label:String,action:()->Unit){TextButton(action,Modifier.fillMaxWidth(),colors=ButtonDefaults.textButtonColors(contentColor=Color.White),contentPadding=PaddingValues(horizontal=12.dp,vertical=10.dp)){Icon(icon,label,Modifier.size(18.dp));Spacer(Modifier.width(10.dp));Text(label,Modifier.weight(1f),textAlign=TextAlign.Start)}}

@Composable private fun ChatPanel(messages:List<ChatMessage>,connected:Boolean,send:(String)->Unit,close:()->Unit,modifier:Modifier){var draft by remember{mutableStateOf("")};Surface(modifier,shape=RoundedCornerShape(14.dp),color=Color(0xF5111111),border=androidx.compose.foundation.BorderStroke(1.dp,Color(0xFF444444)),shadowElevation=20.dp){Column(Modifier.fillMaxSize().imePadding()){Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Room chat",color=Color.White,fontWeight=FontWeight.Bold);Text(if(connected)"Connected" else "Reconnecting…",color=if(connected)Color(0xFF9ED7A5) else Color(0xFFAAAAAA),fontSize=11.sp)};IconButton(close){Icon(Icons.Default.Close,"Close chat",tint=Color.White)}};HorizontalDivider(color=Color(0xFF333333));LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(vertical=12.dp)){if(messages.isEmpty())item{Text("No messages yet",color=Color(0xFF999999),modifier=Modifier.fillMaxWidth(),textAlign=TextAlign.Center)};items(messages,key={it.id}){message->Column(Modifier.fillMaxWidth().background(Color(0xFF1B1B1B),RoundedCornerShape(9.dp)).padding(10.dp)){Text(message.displayName,color=Color.White,fontWeight=FontWeight.Bold,fontSize=12.sp);Text(message.text,color=Color(0xFFE0E0E0),fontSize=14.sp)}}};Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically){OutlinedTextField(draft,{draft=it.take(1000)},Modifier.weight(1f),placeholder={Text("Message")},singleLine=true,colors=OutlinedTextFieldDefaults.colors(focusedTextColor=Color.White,unfocusedTextColor=Color.White,focusedBorderColor=Color(0xFF888888),unfocusedBorderColor=Color(0xFF444444)));IconButton({if(draft.isNotBlank()&&connected){send(draft);draft=""}},enabled=connected&&draft.isNotBlank()){Icon(Icons.Default.Send,"Send",tint=if(connected&&draft.isNotBlank())Color.White else Color.Gray)}}}}}

@Composable private fun VideoRenderer(room:Room,track:VideoTrack,fill:Boolean){val context=LocalContext.current;val renderer=remember{SurfaceViewRenderer(context)};DisposableEffect(track){room.initVideoRenderer(renderer);renderer.setEnableHardwareScaler(true);track.addRenderer(renderer);onDispose{track.removeRenderer(renderer);renderer.release()}};AndroidView(factory={renderer},modifier=Modifier.fillMaxSize(),update={it.setScalingType(if(fill)RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)})}
