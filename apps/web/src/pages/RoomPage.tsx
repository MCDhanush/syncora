import { useCallback, useEffect, useMemo, useState } from 'react'
import type { FormEvent } from 'react'
import { AudioTrack, LiveKitRoom, StartAudio, TrackToggle, useLocalParticipant, useParticipants, useRoomContext, useTracks, VideoTrack } from '@livekit/components-react'
import { RemoteTrackPublication, ScreenSharePresets, Track, VideoQuality } from 'livekit-client'
import type { RoomOptions } from 'livekit-client'
import { Copy, DoorOpen, Expand, Lock, MessageSquare, MonitorUp, MoreVertical, RotateCw, Send, Shrink, Unlock, UserMinus, Volume2, X } from 'lucide-react'
import { Navigate, useNavigate, useParams } from 'react-router-dom'
import { ApiError, api, getSession } from '../lib/api'
import type { Session } from '../lib/types'
import { useRoomMqtt } from '../lib/useRoomMqtt'

const optimizedRoomOptions: RoomOptions = {
  adaptiveStream: true,
  dynacast: true,
  publishDefaults: {
    simulcast: true,
    videoCodec: 'vp8',
    backupCodec: false,
    degradationPreference: 'maintain-framerate',
    screenShareEncoding: {
      maxBitrate: 1_500_000,
      maxFramerate: 30,
      priority: 'high',
    },
  },
}

export function RoomPage() {
  const { roomId = '' } = useParams()
  const session = useMemo(() => getSession(roomId), [roomId])
  const [media, setMedia] = useState(session?.livekit)
  const [connectionKey, setConnectionKey] = useState(0)
  if (!session || !media) return <Navigate to="/" replace />

  async function reconnect() {
    if (!session) return
    try { setMedia(await api.liveKitToken(session)); setConnectionKey(value => value + 1) }
    catch { sessionStorage.removeItem(`session:${session.room.id}`); location.assign('/') }
  }

  return <LiveKitRoom key={connectionKey} serverUrl={media.url} token={media.token} connect audio={false} video={false} options={optimizedRoomOptions} onDisconnected={reconnect} data-lk-theme="default">
    <Room session={session} />
    <StartAudio label="Enable room audio" />
  </LiveKitRoom>
}

function Room({ session }: { session: Session }) {
  const navigate = useNavigate()
  const [panel, setPanel] = useState<'chat' | 'people'>('chat')
  const [mobileOpen, setMobileOpen] = useState(false)
  const [locked, setLocked] = useState(session.room.locked)
  const [draft, setDraft] = useState('')
  const [volume, setVolume] = useState(1)
  const [quality, setQuality] = useState(VideoQuality.HIGH)
  const [fullscreen, setFullscreen] = useState(false)
  const [controlsVisible, setControlsVisible] = useState(true)
  const [mobileMenu, setMobileMenu] = useState(false)
  const [landscapeLocked, setLandscapeLocked] = useState(false)
  const [fillScreen, setFillScreen] = useState(false)
  const [sharing, setSharing] = useState(false)
  const canShareScreen = typeof navigator.mediaDevices?.getDisplayMedia === 'function'
  const { localParticipant } = useLocalParticipant()
  const liveKitRoom = useRoomContext()
  const participants = useParticipants()
  const { messages, connected, send, publishEvent, lastEvent } = useRoomMqtt(session)
  const inviteUrl = `${location.origin}/join/${session.room.id}?invite=${encodeURIComponent(session.inviteToken)}`

  const leave = useCallback((message?: string) => {
    sessionStorage.removeItem(`session:${session.room.id}`)
    if (message) alert(message)
    navigate('/')
  }, [navigate, session.room.id])

  useEffect(() => {
    const beat = () => api.heartbeat(session).catch(error => {
      if (error instanceof ApiError && [401, 403, 404, 410].includes(error.status)) { leave(error.message); return }
      // Render deployments and mobile network changes are temporary. LiveKit and
      // MQTT reconnect independently, so do not eject the participant here.
    })
    beat(); const id = setInterval(beat, 15000); return () => clearInterval(id)
  }, [leave, session])

  useEffect(() => {
    const stopMedia = () => {
      void localParticipant.setMicrophoneEnabled(false)
      void localParticipant.setScreenShareEnabled(false)
      if (localParticipant.isScreenShareEnabled) void api.releasePresenter(session)
      void liveKitRoom.disconnect(true)
    }
    window.addEventListener('pagehide', stopMedia)
    return () => { window.removeEventListener('pagehide', stopMedia) }
  }, [liveKitRoom, localParticipant, publishEvent, session])

  useEffect(() => {
    if (session.participant.role !== 'host') return
    const confirmHostExit = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = '' }
    window.addEventListener('beforeunload', confirmHostExit)
    return () => window.removeEventListener('beforeunload', confirmHostExit)
  }, [session.participant.role])

  useEffect(() => {
    if (!lastEvent) return
    if (lastEvent.type === 'room.ended') leave('The host ended the room.')
    if (lastEvent.type === 'participant.removed' && lastEvent.participantId === session.participant.id) leave('The host removed you from the room.')
  }, [lastEvent, leave, session.participant.id])

  useEffect(() => {
    const listener = () => {
      const active = Boolean(document.fullscreenElement); setFullscreen(active)
      if (!active) { (screen.orientation as ScreenOrientation & { unlock?: () => void }).unlock?.(); setLandscapeLocked(false); setMobileMenu(false); setControlsVisible(true) }
    }
    document.addEventListener('fullscreenchange', listener); return () => document.removeEventListener('fullscreenchange', listener)
  }, [])

  useEffect(() => {
    if (!fullscreen || !controlsVisible || mobileMenu) return
    const timer = window.setTimeout(() => setControlsVisible(false), 3000)
    return () => window.clearTimeout(timer)
  }, [controlsVisible, fullscreen, mobileMenu])

  async function submit(event: FormEvent) { event.preventDefault(); if (send(draft)) setDraft('') }
  async function toggleLock() { try { const result = await api.lock(session, !locked); setLocked(result.locked) } catch (error) { alert(error instanceof Error ? error.message : 'Failed') } }
  async function toggleShare() {
    if (!canShareScreen) { alert('Screen sharing is not supported by this mobile browser. You can still watch, talk, and chat. Use a desktop browser to present.'); return }
    try {
      if (sharing) {
        await localParticipant.setScreenShareEnabled(false); await api.releasePresenter(session)
        publishEvent({ type: 'presenter.changed' }); setSharing(false); return
      }
      await api.claimPresenter(session)
      try {
        await localParticipant.setScreenShareEnabled(true, {
          audio: true,
          resolution: ScreenSharePresets.h720fps30.resolution,
          contentHint: 'motion',
          selfBrowserSurface: 'exclude',
          surfaceSwitching: 'include',
          systemAudio: 'include',
        })
        setSharing(true); publishEvent({ type: 'presenter.changed', presenterId: session.participant.id })
      }
      catch (error) { await api.releasePresenter(session); throw error }
    } catch (error) { alert(error instanceof Error ? error.message : 'Unable to share screen') }
  }
  async function endRoom() { if (!confirm('End this room for everyone?')) return; await api.end(session); publishEvent({ type: 'room.ended' }); leave() }
  async function removeParticipant(participantId: string) { if (!confirm('Remove this participant?')) return; await api.removeParticipant(session, participantId); publishEvent({ type: 'participant.removed', participantId }) }
  async function toggleFullscreen() { if (document.fullscreenElement) await document.exitFullscreen(); else await document.querySelector('.stage')?.requestFullscreen() }
  async function toggleOrientation() {
    const orientation = screen.orientation as ScreenOrientation & { lock?: (value: 'landscape') => Promise<void>; unlock?: () => void }
    if (!orientation?.lock) { alert('Automatic screen rotation is not supported by this browser. Rotate your phone manually.'); return }
    try {
      if (landscapeLocked) { orientation.unlock?.(); setLandscapeLocked(false) }
      else { await orientation.lock('landscape'); setLandscapeLocked(true) }
    } catch { alert('Allow fullscreen and enable auto-rotate on your phone, then try again.') }
  }

  return <main className="room-shell">
    <MediaAudio sharedVolume={volume} />
    <header className="room-header">
      <div><a className="brand compact" href="/"><img className="brand-logo" src="/syncora-logo.svg" alt="" /> Syncora</a><span className="divider" /><strong>{session.room.name}</strong></div>
      <div className="header-actions"><span className="live"><i /> LIVE</span><button className="icon-text" onClick={() => navigator.clipboard.writeText(inviteUrl)}><Copy size={16} /> Invite</button><button className="mobile-panel" onClick={() => setMobileOpen(true)}><MessageSquare size={19} /></button></div>
    </header>
    <div className="room-grid">
      <section className={`stage ${controlsVisible ? 'controls-visible' : ''}`} onPointerDown={() => { if (fullscreen) { setControlsVisible(value => !value); setMobileMenu(false) } }}>
        <ScreenStage quality={quality} fillScreen={fillScreen} />
        <button className="fullscreen-more" aria-label="Show fullscreen controls" onPointerDown={event => event.stopPropagation()} onClick={() => { setControlsVisible(true); setMobileMenu(value => !value) }}><MoreVertical /></button>
        {mobileMenu && <div className="fullscreen-menu" onPointerDown={event => event.stopPropagation()}><span>View only</span><TrackToggle source={Track.Source.Microphone}>Microphone</TrackToggle><button onClick={() => setFillScreen(value => !value)}><Expand />{fillScreen ? 'Fit entire video' : 'Fill screen'}</button><button onClick={toggleOrientation}><RotateCw />{landscapeLocked ? 'Unlock rotation' : 'Rotate screen'}</button><button onClick={toggleFullscreen}><Shrink />Exit fullscreen</button></div>}
        <div className="controls">
          <TrackToggle source={Track.Source.Microphone}>Mic</TrackToggle>
          <button onClick={toggleShare} disabled={!canShareScreen} title={canShareScreen ? 'Share a browser tab, window, or screen' : 'Presenting requires a desktop browser'}><MonitorUp />{sharing ? 'Stop sharing' : canShareScreen ? 'Share screen' : 'View only'}</button>
          {!canShareScreen && <span className="mobile-view-note">Present from desktop</span>}
          <label className="volume-control" title="Shared video volume"><Volume2 /><input aria-label="Shared video volume" type="range" min="0" max="1" step="0.05" value={volume} onChange={event => setVolume(Number(event.target.value))} /></label>
          <select aria-label="Video quality" value={quality} onChange={event => setQuality(Number(event.target.value) as VideoQuality)}><option value={VideoQuality.HIGH}>720p smooth</option><option value={VideoQuality.LOW}>Low data</option></select>
          <button onClick={toggleFullscreen}>{fullscreen ? <Shrink /> : <Expand />}{fullscreen ? 'Exit' : 'Theater'}</button>
          {session.participant.role === 'host' && <><button onClick={toggleLock}>{locked ? <Unlock /> : <Lock />}{locked ? 'Unlock' : 'Lock'}</button><button className="danger" onClick={endRoom}><DoorOpen />End</button></>}
        </div>
      </section>
      <aside className={`side-panel ${mobileOpen ? 'open' : ''}`}>
        <div className="panel-head"><div className="tabs"><button className={panel === 'chat' ? 'active' : ''} onClick={() => setPanel('chat')}>Chat</button><button className={panel === 'people' ? 'active' : ''} onClick={() => setPanel('people')}>People <span>{participants.length}</span></button></div><button className="close-panel" onClick={() => setMobileOpen(false)}><X /></button></div>
        {panel === 'chat' ? <><div className="messages">{messages.length === 0 && <div className="empty"><MessageSquare /><b>No messages yet</b><p>Say hello to everyone.</p></div>}{messages.map(message => <div className="message" key={message.id}><div><b>{message.displayName}</b><time>{new Date(message.timestamp).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</time></div><p>{message.text}</p></div>)}</div><form className="chat-form" onSubmit={submit}><div className="mqtt-state"><i className={connected ? 'online' : ''} />{connected ? 'Connected' : 'Reconnecting…'}</div><div><input value={draft} onChange={event => setDraft(event.target.value)} maxLength={1000} placeholder="Message the room" /><button disabled={!connected || !draft.trim()}><Send size={17} /></button></div></form></> : <div className="people-list">{participants.map(participant => <div key={participant.identity} className="person"><span>{(participant.name || '?')[0].toUpperCase()}</span><div><b>{participant.name || 'Guest'} {participant.identity === session.participant.id && '(you)'}</b><small>{participant.isMicrophoneEnabled ? 'Microphone on' : 'Muted'}</small></div>{session.participant.role === 'host' && participant.identity !== session.participant.id && <button className="remove-person" title="Remove participant" onClick={() => removeParticipant(participant.identity)}><UserMinus /></button>}</div>)}</div>}
      </aside>
    </div>
  </main>
}

function MediaAudio({ sharedVolume }: { sharedVolume: number }) {
  const tracks = useTracks([Track.Source.Microphone, Track.Source.ScreenShareAudio], { onlySubscribed: true })
  return <>{tracks.map(track => <AudioTrack key={`${track.participant.identity}-${track.source}`} trackRef={track} volume={track.source === Track.Source.ScreenShareAudio ? sharedVolume : 1} />)}</>
}

function ScreenStage({ quality, fillScreen }: { quality: VideoQuality; fillScreen: boolean }) {
  const tracks = useTracks([Track.Source.ScreenShare], { onlySubscribed: true })
  const publication = tracks[0]?.publication
  useEffect(() => { if (publication instanceof RemoteTrackPublication) publication.setVideoQuality(quality) }, [quality, publication])
  if (!tracks.length) return <div className="waiting"><div className="screen-icon"><MonitorUp /></div><h2>Nothing is being shared</h2><p>Use <b>Share screen</b> below to start the watch party.</p><small>For the best audio, share a browser tab and enable “Share tab audio”.</small></div>
  if (tracks[0].participant.isLocal) return <div className="waiting presenter-placeholder"><div className="screen-icon"><MonitorUp /></div><h2>You’re sharing your screen</h2><p>Your local preview is hidden to prevent the mirror effect.</p><small>Viewers can still see the shared content.</small></div>
  return <div className={`shared-screen ${fillScreen ? 'fill-mode' : ''}`}><VideoTrack trackRef={tracks[0]} /><div className="presenting">{tracks[0].participant.name} is presenting</div></div>
}
