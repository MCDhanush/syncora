import { useEffect, useMemo, useState } from 'react'
import type { FormEvent } from 'react'
import { LiveKitRoom, RoomAudioRenderer, StartAudio, TrackToggle, useParticipants, useTracks, VideoTrack } from '@livekit/components-react'
import { Track } from 'livekit-client'
import { Copy, DoorOpen, Lock, MessageSquare, MonitorUp, Send, Unlock, X } from 'lucide-react'
import { Navigate, useNavigate, useParams } from 'react-router-dom'
import { api, getSession } from '../lib/api'
import type { Session } from '../lib/types'
import { useRoomMqtt } from '../lib/useRoomMqtt'

export function RoomPage() {
  const { roomId = '' } = useParams(); const session = useMemo(() => getSession(roomId), [roomId])
  if (!session) return <Navigate to="/" replace />
  return <LiveKitRoom serverUrl={session.livekit.url} token={session.livekit.token} connect audio={false} video={false} data-lk-theme="default"><Room session={session} /><RoomAudioRenderer /><StartAudio label="Enable room audio" /></LiveKitRoom>
}

function Room({ session }: { session: Session }) {
  const navigate = useNavigate(); const [panel, setPanel] = useState<'chat' | 'people'>('chat'); const [mobileOpen, setMobileOpen] = useState(false); const [locked, setLocked] = useState(session.room.locked)
  const { messages, connected, send } = useRoomMqtt(session); const [draft, setDraft] = useState(''); const participants = useParticipants()
  const inviteUrl = `${location.origin}/join/${session.room.id}?invite=${encodeURIComponent(session.inviteToken)}`
  useEffect(() => { const beat = () => api.heartbeat(session).catch(() => { sessionStorage.removeItem(`session:${session.room.id}`); navigate('/') }); const id = setInterval(beat, 30000); return () => clearInterval(id) }, [navigate, session])
  async function submit(e: FormEvent) { e.preventDefault(); if (send(draft)) setDraft('') }
  async function toggleLock() { try { const r = await api.lock(session, !locked); setLocked(r.locked) } catch (e) { alert(e instanceof Error ? e.message : 'Failed') } }
  async function end() { if (confirm('End this room for everyone?')) { await api.end(session); sessionStorage.removeItem(`session:${session.room.id}`); navigate('/') } }
  return <main className="room-shell">
    <header className="room-header"><div><a className="brand compact" href="/"><span className="brand-mark">F</span> FWV</a><span className="divider" /><strong>{session.room.name}</strong></div><div className="header-actions"><span className="live"><i /> LIVE</span><button className="icon-text" onClick={() => navigator.clipboard.writeText(inviteUrl)}><Copy size={16} /> Invite</button><button className="mobile-panel" onClick={() => setMobileOpen(true)}><MessageSquare size={19} /></button></div></header>
    <div className="room-grid"><section className="stage"><ScreenStage /><div className="controls"><TrackToggle source={Track.Source.Microphone}>Mic</TrackToggle><TrackToggle source={Track.Source.ScreenShare}>Share screen</TrackToggle>{session.participant.role === 'host' && <><button onClick={toggleLock}>{locked ? <Unlock /> : <Lock />}{locked ? 'Unlock' : 'Lock'}</button><button className="danger" onClick={end}><DoorOpen />End</button></>}</div></section>
      <aside className={`side-panel ${mobileOpen ? 'open' : ''}`}><div className="panel-head"><div className="tabs"><button className={panel === 'chat' ? 'active' : ''} onClick={() => setPanel('chat')}>Chat</button><button className={panel === 'people' ? 'active' : ''} onClick={() => setPanel('people')}>People <span>{participants.length}</span></button></div><button className="close-panel" onClick={() => setMobileOpen(false)}><X /></button></div>
        {panel === 'chat' ? <><div className="messages">{messages.length === 0 && <div className="empty"><MessageSquare /><b>No messages yet</b><p>Say hello to everyone.</p></div>}{messages.map(m => <div className="message" key={m.id}><div><b>{m.displayName}</b><time>{new Date(m.timestamp).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</time></div><p>{m.text}</p></div>)}</div><form className="chat-form" onSubmit={submit}><div className="mqtt-state"><i className={connected ? 'online' : ''} />{connected ? 'Connected' : 'Reconnecting…'}</div><div><input value={draft} onChange={e => setDraft(e.target.value)} maxLength={1000} placeholder="Message the room" /><button disabled={!connected || !draft.trim()}><Send size={17} /></button></div></form></> : <div className="people-list">{participants.map(p => <div key={p.identity} className="person"><span>{(p.name || '?')[0].toUpperCase()}</span><div><b>{p.name || 'Guest'} {p.identity === session.participant.id && '(you)'}</b><small>{p.isMicrophoneEnabled ? 'Microphone on' : 'Muted'}</small></div></div>)}</div>}</aside></div>
  </main>
}

function ScreenStage() { const tracks = useTracks([Track.Source.ScreenShare], { onlySubscribed: true }); if (!tracks.length) return <div className="waiting"><div className="screen-icon"><MonitorUp /></div><h2>Nothing is being shared</h2><p>Use <b>Share screen</b> below to start the watch party.</p><small>For the best audio, share a browser tab and enable “Share tab audio”.</small></div>; return <div className="shared-screen"><VideoTrack trackRef={tracks[0]} /><div className="presenting">{tracks[0].participant.name} is presenting</div></div> }
