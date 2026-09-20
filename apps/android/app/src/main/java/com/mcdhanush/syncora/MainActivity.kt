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
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.renderer.SurfaceViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.track.VideoTrack
import io.livekit.android.room.track.screencapture.ScreenCaptureParams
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
    private var pendingRoomId by mutableStateOf<String?>(null)
    private var pendingInvite by mutableStateOf<String?>(null)
    private val api by lazy { Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL).addConverterFactory(GsonConverterFactory.create()).build().create(SyncoraApi::class.java) }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val screenCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) return@registerForActivityResult
        lifecycleScope.launch { runCatching { liveKitRoom.localParticipant.setScreenShareEnabled(true, ScreenCaptureParams(result.data!!)) }.onSuccess { sharing = true }.onFailure(::showError) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        liveKitRoom = LiveKit.create(applicationContext)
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
            is AppScreen.InRoom -> NativeRoomScreen(current.session, liveKitRoom, remoteVideo, microphoneOn, sharing, ::copyRoomCode, ::copyInvite, ::shareInvite, ::toggleMicrophone, ::toggleScreenShare, ::leaveRoom)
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
            screen = AppScreen.InRoom(session)
        }.onFailure { screen = AppScreen.Home; showError(it) }
    }

    private fun toggleMicrophone() = lifecycleScope.launch { runCatching { liveKitRoom.localParticipant.setMicrophoneEnabled(!microphoneOn) }.onSuccess { microphoneOn = !microphoneOn }.onFailure(::showError) }
    private fun toggleScreenShare(session: SessionResponse) = lifecycleScope.launch {
        if (sharing) { liveKitRoom.localParticipant.setScreenShareEnabled(false); runCatching { api.releasePresenter(session.room.id, bearer(session)) }; sharing = false }
        else runCatching { api.claimPresenter(session.room.id, bearer(session)) }.onSuccess { val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager; screenCapture.launch(manager.createScreenCaptureIntent()) }.onFailure(::showError)
    }
    private fun leaveRoom(session: SessionResponse) = lifecycleScope.launch { if (session.participant.role == "host") runCatching { api.endRoom(session.room.id, bearer(session)) }; liveKitRoom.disconnect(); remoteVideo = null; screen = AppScreen.Home }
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
    override fun onDestroy() { liveKitRoom.disconnect(); super.onDestroy() }
}

@Composable private fun SyncoraTheme(content: @Composable () -> Unit) { MaterialTheme(colorScheme=darkColorScheme(background=Color(0xFF080808),surface=Color(0xFF111111),surfaceVariant=Color(0xFF181818),primary=Color(0xFFF7F7F5),onPrimary=Color.Black,onBackground=Color(0xFFF7F7F5),onSurface=Color(0xFFF7F7F5),onSurfaceVariant=Color(0xFFB5B5B5),outline=Color(0xFF4A4A4A),error=Color(0xFFFFB4AB)),typography=Typography(bodyLarge=MaterialTheme.typography.bodyLarge.copy(color=Color(0xFFF7F7F5)),bodyMedium=MaterialTheme.typography.bodyMedium.copy(color=Color(0xFFB5B5B5)),titleLarge=MaterialTheme.typography.titleLarge.copy(fontWeight=FontWeight.Bold,color=Color(0xFFF7F7F5))),content=content) }

@Composable private fun Brand(compact: Boolean = false) { Row(verticalAlignment=Alignment.CenterVertically){Image(painterResource(R.drawable.syncora_logo),"Syncora logo",Modifier.size(if(compact)32.dp else 40.dp),contentScale=ContentScale.Fit);Spacer(Modifier.width(10.dp));Text("Syncora",fontSize=if(compact)18.sp else 22.sp,fontWeight=FontWeight.Bold)} }

@Composable private fun ConnectingScreen(){val pulse=rememberInfiniteTransition(label="connecting");val scale by pulse.animateFloat(0.94f,1.04f,infiniteRepeatable(tween(750,easing=FastOutSlowInEasing),RepeatMode.Reverse),label="logo pulse");Column(Modifier.fillMaxSize().background(Color(0xFF080808)).navigationBarsPadding(),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){Image(painterResource(R.drawable.syncora_logo),"Syncora",Modifier.size(72.dp).scale(scale));Spacer(Modifier.height(22.dp));Text("Opening your room…",fontSize=18.sp,fontWeight=FontWeight.SemiBold);Spacer(Modifier.height(8.dp));Text("Connecting securely",color=Color(0xFF9A9A9A));Spacer(Modifier.height(24.dp));LinearProgressIndicator(Modifier.width(150.dp).height(3.dp).clip(RoundedCornerShape(50)))} }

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

@Composable private fun StartCard(joining:Boolean,deepLinkJoining:Boolean,room:String,roomCode:String,name:String,setRoom:(String)->Unit,setRoomCode:(String)->Unit,setName:(String)->Unit,submit:()->Unit,setJoining:(Boolean)->Unit,modifier:Modifier){Surface(modifier.animateContentSize(tween(280,easing=FastOutSlowInEasing)),shape=RoundedCornerShape(18.dp),color=Color(0xF2111111),border=androidx.compose.foundation.BorderStroke(1.dp,Color(0xFF383838)),shadowElevation=18.dp){Column(Modifier.padding(22.dp)){AnimatedContent(joining,label="card heading"){Text(if(it)"Join the room" else "Start a room",fontSize=19.sp,fontWeight=FontWeight.Bold)};Spacer(Modifier.height(14.dp));AnimatedContent(targetState=joining,transitionSpec={fadeIn(tween(180)) togetherWith fadeOut(tween(120))},label="room input"){isJoining->if(isJoining&&!deepLinkJoining)OutlinedTextField(roomCode,setRoomCode,Modifier.fillMaxWidth(),label={Text("Room code or invite link")},singleLine=true,shape=RoundedCornerShape(10.dp))else if(!isJoining)OutlinedTextField(room,setRoom,Modifier.fillMaxWidth(),label={Text("Room name")},singleLine=true,shape=RoundedCornerShape(10.dp))};Spacer(Modifier.height(10.dp));OutlinedTextField(name,setName,Modifier.fillMaxWidth(),label={Text("Your name")},singleLine=true,shape=RoundedCornerShape(10.dp));Spacer(Modifier.height(16.dp));Button(submit,enabled=name.isNotBlank()&&if(joining)deepLinkJoining||roomCode.isNotBlank() else room.isNotBlank(),modifier=Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(10.dp)){AnimatedContent(joining,label="submit label"){Text(if(it)"Join room" else "Create room",fontWeight=FontWeight.Bold)};Spacer(Modifier.width(8.dp));Icon(Icons.Default.ArrowForward,null,Modifier.size(18.dp))};if(!deepLinkJoining){Spacer(Modifier.height(8.dp));TextButton({setJoining(!joining)},Modifier.fillMaxWidth()){Text(if(joining)"Create a new room" else "Join with a room code")}};Text("No account needed. Rooms expire automatically.",Modifier.fillMaxWidth(),textAlign=TextAlign.Center,fontSize=11.sp,color=Color.Gray)}}}

@Composable private fun NativeRoomScreen(session: SessionResponse, room: Room, track: VideoTrack?, mic: Boolean, sharing: Boolean, copyRoomCode:(SessionResponse)->Unit, copyInvite:(SessionResponse)->Unit, shareInvite:(SessionResponse)->Unit, toggleMic:()->Unit, toggleShare:(SessionResponse)->Unit, leave:(SessionResponse)->Unit) {
    Column(Modifier.fillMaxSize().background(Color(0xFF080808))){
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp).border(0.5.dp,Color(0xFF292929)).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){Brand(true);Spacer(Modifier.width(8.dp));Box(Modifier.width(1.dp).height(24.dp).background(Color(0xFF333333)));Spacer(Modifier.width(8.dp));Text(session.room.name,Modifier.weight(1f),maxLines=1);IconButton({copyRoomCode(session)}){Icon(Icons.Default.Pin,"Copy room code",Modifier.size(19.dp))};IconButton({copyInvite(session)}){Icon(Icons.Default.ContentCopy,"Copy invite link",Modifier.size(19.dp))};IconButton({shareInvite(session)}){Icon(Icons.Default.Share,"Share invite",Modifier.size(20.dp))} }
        Box(Modifier.fillMaxWidth().weight(1f).padding(10.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF101010)),contentAlignment=Alignment.Center){
            AnimatedContent(targetState=track,transitionSpec={fadeIn(tween(280)) togetherWith fadeOut(tween(180))},label="video state"){activeTrack->if(activeTrack==null)Column(horizontalAlignment=Alignment.CenterHorizontally){Surface(shape=RoundedCornerShape(18.dp),color=Color.White){Icon(Icons.Default.PresentToAll,null,Modifier.padding(17.dp).size(30.dp),tint=Color.Black)};Spacer(Modifier.height(18.dp));Text(if(sharing)"You’re sharing your screen" else "Nothing is being shared",fontSize=20.sp,fontWeight=FontWeight.Bold);Spacer(Modifier.height(7.dp));Text(if(sharing)"Viewers can see your screen." else "Start sharing when everyone is ready.",color=Color.Gray)}else key(activeTrack){VideoRenderer(room,activeTrack)}}
        }
        Surface(color=Color(0xFF0D0D0D),tonalElevation=8.dp){Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).navigationBarsPadding().padding(12.dp),horizontalArrangement=Arrangement.spacedBy(9.dp,Alignment.CenterHorizontally)){ControlButton(if(mic)Icons.Default.MicOff else Icons.Default.Mic,if(mic)"Mute" else "Mic",toggleMic);ControlButton(if(sharing)Icons.Default.StopScreenShare else Icons.Default.PresentToAll,if(sharing)"Stop" else "Share",{toggleShare(session)});ControlButton(Icons.Default.ExitToApp,"Exit",{leave(session)},true)}}
    }
}

@Composable private fun ControlButton(icon:androidx.compose.ui.graphics.vector.ImageVector,label:String,action:()->Unit,danger:Boolean=false){OutlinedButton(action,shape=RoundedCornerShape(10.dp),colors=ButtonDefaults.outlinedButtonColors(contentColor=if(danger)Color(0xFFFFBDBD) else Color.White)){Icon(icon,null,Modifier.size(18.dp));Spacer(Modifier.width(7.dp));Text(label)}}

@Composable private fun VideoRenderer(room:Room,track:VideoTrack){val context=LocalContext.current;val renderer=remember{SurfaceViewRenderer(context)};DisposableEffect(track){room.initVideoRenderer(renderer);track.addRenderer(renderer);onDispose{track.removeRenderer(renderer);renderer.release()}};AndroidView(factory={renderer},modifier=Modifier.fillMaxSize())}
